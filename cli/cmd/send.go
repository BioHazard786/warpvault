package cmd

import (
	"archive/zip"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"

	"github.com/spf13/cobra"

	"github.com/BioHazard786/warpvault/cli/internal/client"
	"github.com/BioHazard786/warpvault/cli/internal/config"
	"github.com/BioHazard786/warpvault/cli/internal/vault"
)

var (
	sendFile       string
	sendExpiry     string
	sendPassphrase bool
	sendJSON       bool
	sendViews      int
	sendIPs        []string
)

var sendCmd = &cobra.Command{
	Use:     "send [text]",
	Aliases: []string{"put", "create"},
	Short:   "Encrypt and upload text, a file, or stdin",
	Long: `Encrypts locally, uploads the ciphertext and prints a link containing the key.
By default the secret burns after the first read; use --expiry to keep it for a while instead, and
--views to cap how often it can be read within that time.
Add --passphrase to also require a passphrase (asked without echo; or set WARPVAULT_PASSPHRASE).
Add --ip to only let certain IP addresses or ranges open it; "--ip me" is this machine's address.
-f also takes a directory, which is zipped first.`,
	RunE: runSend,
}

func init() {
	f := sendCmd.Flags()
	f.StringVarP(&sendFile, "file", "f", "", "file (or directory, zipped) to encrypt and upload")
	f.StringVarP(&sendExpiry, "expiry", "e", "burn", "burn (single read) or a duration the server allows, e.g. 1h, 24h")
	f.BoolVarP(&sendPassphrase, "passphrase", "p", false, "also require a passphrase to open it")
	f.IntVar(&sendViews, "views", 0, "destroy it after this many reads (within --expiry)")
	f.StringSliceVar(&sendIPs, "ip", nil, `only these IP addresses or CIDR ranges can open it; "me" = this machine (repeat or comma-separate)`)
	f.BoolVar(&sendJSON, "json", false, "print the result as JSON")
	// root runs `send` for piped input, so the flags must exist there too
	rootCmd.Flags().AddFlagSet(f)
}

func runSend(cmd *cobra.Command, args []string) error {
	var secret vault.Secret
	switch {
	case sendFile != "":
		st, err := os.Stat(sendFile)
		if err != nil {
			return err
		}
		name := filepath.Base(filepath.Clean(sendFile))
		var data []byte
		if st.IsDir() {
			data, err = zipDir(sendFile)
			name += ".zip"
		} else {
			data, err = os.ReadFile(sendFile)
		}
		if err != nil {
			return err
		}
		secret = vault.Secret{Kind: vault.File, Name: name, Data: data}
	case len(args) > 0:
		secret = vault.Secret{Kind: vault.Text, Data: []byte(strings.Join(args, " "))}
	case !isTerminal(os.Stdin):
		data, err := io.ReadAll(os.Stdin)
		if err != nil {
			return fmt.Errorf("reading stdin: %w", err)
		}
		secret = vault.Secret{Kind: vault.Text, Data: data}
	default:
		return errors.New("nothing to send: pass text, use -f <file>, or pipe data in")
	}
	if len(secret.Data) == 0 {
		return errors.New("secret is empty")
	}

	passphrase := os.Getenv("WARPVAULT_PASSPHRASE")
	if sendPassphrase && passphrase == "" {
		p, err := promptSecret("Passphrase: ")
		if err != nil {
			return err
		}
		again, err := promptSecret("Repeat passphrase: ")
		if err != nil {
			return err
		}
		if p == "" || p != again {
			return errors.New("passphrases are empty or do not match")
		}
		passphrase = p
	}

	server, _, err := config.Resolve(flagServer)
	if err != nil {
		return err
	}
	token, _ := config.ResolveAuth(flagAuth, server)
	c := client.New(server, token)

	var ips []string
	for _, ip := range sendIPs {
		if strings.EqualFold(strings.TrimSpace(ip), "me") {
			info, err := c.Info(cmd.Context())
			if err != nil {
				return err
			}
			if info.ClientIP == "" {
				return errors.New(`this server doesn't report your address; give it explicitly instead of "me"`)
			}
			ip = info.ClientIP
		}
		ips = append(ips, ip)
	}

	key, err := vault.NewKey()
	if err != nil {
		return err
	}
	blob, err := vault.Seal(secret, key, passphrase)
	if err != nil {
		return err
	}
	res, err := c.Create(cmd.Context(), blob, client.CreateOptions{Expiry: sendExpiry, Views: sendViews, IPs: ips})
	if err != nil {
		return err
	}

	// An older server ignores ip and views, which would leave the secret looser than asked: don't hand out that link.
	if (len(ips) > 0 && !res.IPLocked) || (sendViews > 0 && res.MaxViews != sendViews) {
		_ = c.Delete(cmd.Context(), res.ID, res.DeleteToken)
		return errors.New("this server doesn't support --ip or --views yet; the secret was deleted, nothing was shared")
	}
	link := res.URL + "#" + key
	switch {
	case sendJSON:
		enc := json.NewEncoder(os.Stdout)
		enc.SetIndent("", "  ")
		return enc.Encode(map[string]any{
			"id": res.ID, "link": link, "delete_url": res.DeleteURL, "delete_token": res.DeleteToken,
			"size_bytes": res.SizeBytes, "expires_at": res.ExpiresAt, "burn": res.Burn, "passphrase": passphrase != "",
			"max_views": res.MaxViews, "ip_locked": res.IPLocked,
		})
	case flagQuiet:
		fmt.Println(link)
	default:
		fmt.Printf("\n  Link     %s\n", link)
		if res.Burn && res.MaxViews > 1 {
			fmt.Printf("  Expires  after %d reads (or %s)\n", res.MaxViews, res.ExpiresAt.Local().Format("2006-01-02 15:04"))
		} else if res.Burn {
			fmt.Printf("  Expires  after the first read (or %s)\n", res.ExpiresAt.Local().Format("2006-01-02 15:04"))
		} else {
			fmt.Printf("  Expires  %s\n", res.ExpiresAt.Local().Format("2006-01-02 15:04 MST"))
		}
		if passphrase != "" {
			fmt.Printf("  Needs    the passphrase you set\n")
		}
		if res.IPLocked {
			fmt.Printf("  Opens    only from %s\n", strings.Join(ips, ", "))
		}
		fmt.Printf("  Destroy  %s\n\n", res.DeleteURL)
		fmt.Printf("  Keep the whole link, including #…; without it nobody can decrypt this.\n\n")
	}
	return nil
}

// zipDir zips every regular file under dir in memory, with paths starting at dir's own name, the way
// the web app zips a dropped folder. Symlinks and other special files are skipped.
func zipDir(dir string) ([]byte, error) {
	root := filepath.Clean(dir)
	base := filepath.Base(root)
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	files := 0
	err := filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil || !d.Type().IsRegular() {
			return err
		}
		rel, err := filepath.Rel(root, path)
		if err != nil {
			return err
		}
		info, err := d.Info()
		if err != nil {
			return err
		}
		hdr, err := zip.FileInfoHeader(info)
		if err != nil {
			return err
		}
		hdr.Name, hdr.Method = base+"/"+filepath.ToSlash(rel), zip.Deflate
		files++
		w, err := zw.CreateHeader(hdr)
		if err != nil {
			return err
		}
		f, err := os.Open(path)
		if err != nil {
			return err
		}
		defer f.Close()
		_, err = io.Copy(w, f)
		return err
	})
	if err != nil {
		return nil, err
	}
	if files == 0 {
		return nil, fmt.Errorf("%s has no files to send", dir)
	}
	if err := zw.Close(); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}
