package database

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	_ "modernc.org/sqlite"
)

// SecretRecord models a confidential vault secret stored in the database.
type SecretRecord struct {
	ID            string     `json:"id"`
	SizeBytes     int64      `json:"size_bytes"`
	StoragePath   string     `json:"storage_path"`
	DeleteToken   string     `json:"delete_token"`
	UploaderIP    string     `json:"uploader_ip"`
	IsBurnOnRead  bool       `json:"is_burn_on_read"`
	DownloadCount int        `json:"download_count"`
	MaxViews      int        `json:"max_views"`   // view limit of a burn secret (1 = classic burn); 0 = unlimited
	AllowedIPs    string     `json:"allowed_ips"` // canonical CIDR list (util.ParseAllowedIPs); empty = no lock
	CreatedAt     time.Time  `json:"created_at"`
	ExpiresAt     time.Time  `json:"expires_at"`
	DeletedAt     *time.Time `json:"deleted_at,omitempty"`
}

const secretColumns = `id, size_bytes, storage_path, delete_token, uploader_ip,
	is_burn_on_read, download_count, created_at, expires_at, deleted_at, max_views, allowed_ips`

// DB encapsulates the SQLite database connection and operations.
type DB struct {
	db             *sql.DB
	usageMu        sync.RWMutex
	cachedUsage    int64
	usageCacheTime time.Time
}

// Open initializes SQLite in WAL mode with connection pooling and executes schema migrations.
func Open(dbPath string) (*DB, error) {
	dir := filepath.Dir(dbPath)
	if err := os.MkdirAll(dir, 0755); err != nil {
		return nil, fmt.Errorf("failed to create database directory %s: %w", dir, err)
	}

	dsn := fmt.Sprintf("file:%s?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=synchronous(NORMAL)&_pragma=foreign_keys(ON)", dbPath)
	sqlDB, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, fmt.Errorf("failed to open sqlite database: %w", err)
	}

	// SQLite WAL mode supports multiple concurrent readers and 1 writer
	sqlDB.SetMaxOpenConns(1)
	sqlDB.SetMaxIdleConns(1)
	sqlDB.SetConnMaxLifetime(0)

	db := &DB{db: sqlDB}
	if err := db.migrate(); err != nil {
		_ = sqlDB.Close()
		return nil, fmt.Errorf("failed to run database migrations: %w", err)
	}

	return db, nil
}

// PingContext verifies the database connection is alive.
func (db *DB) PingContext(ctx context.Context) error {
	return db.db.PingContext(ctx)
}

// Close closes the underlying database connection.
func (db *DB) Close() error {
	return db.db.Close()
}

func (db *DB) migrate() error {
	query := `
	CREATE TABLE IF NOT EXISTS secrets (
		id TEXT PRIMARY KEY,
		size_bytes INTEGER NOT NULL,
		storage_path TEXT NOT NULL,
		delete_token TEXT NOT NULL UNIQUE,
		uploader_ip TEXT NOT NULL,
		is_burn_on_read INTEGER NOT NULL DEFAULT 1,
		download_count INTEGER NOT NULL DEFAULT 0,
		created_at DATETIME NOT NULL,
		expires_at DATETIME NOT NULL,
		deleted_at DATETIME
	);

	CREATE INDEX IF NOT EXISTS idx_secrets_expires_at ON secrets(expires_at) WHERE deleted_at IS NULL;
	CREATE INDEX IF NOT EXISTS idx_secrets_gc ON secrets(deleted_at) WHERE storage_path != '';
	`
	if _, err := db.db.Exec(query); err != nil {
		return err
	}
	// Columns added after the first release.
	if err := db.addColumn("max_views", "INTEGER NOT NULL DEFAULT 0"); err != nil {
		return err
	}
	if err := db.addColumn("allowed_ips", "TEXT NOT NULL DEFAULT ''"); err != nil {
		return err
	}
	// Burn secrets from before view limits allow one view. Runs every start, so an interrupted upgrade heals.
	_, err := db.db.Exec(`UPDATE secrets SET max_views = 1 WHERE is_burn_on_read = 1 AND max_views = 0`)
	return err
}

// addColumn adds a column to secrets unless it already exists.
func (db *DB) addColumn(name, def string) error {
	var has int
	if err := db.db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('secrets') WHERE name = ?`, name).Scan(&has); err != nil || has > 0 {
		return err
	}
	_, err := db.db.Exec(`ALTER TABLE secrets ADD COLUMN ` + name + ` ` + def)
	return err
}

// InsertSecret stores secret metadata in the database.
func (db *DB) InsertSecret(ctx context.Context, s *SecretRecord) error {
	if s.IsBurnOnRead && s.MaxViews == 0 {
		s.MaxViews = 1
	}
	query := `
	INSERT INTO secrets (
		id, size_bytes, storage_path, delete_token, uploader_ip,
		is_burn_on_read, download_count, created_at, expires_at, max_views, allowed_ips
	) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	`
	_, err := db.db.ExecContext(ctx, query,
		s.ID,
		s.SizeBytes,
		s.StoragePath,
		s.DeleteToken,
		s.UploaderIP,
		s.IsBurnOnRead,
		s.DownloadCount,
		s.CreatedAt.UTC(),
		s.ExpiresAt.UTC(),
		s.MaxViews,
		s.AllowedIPs,
	)
	if err == nil {
		db.invalidateUsageCache()
	}
	return err
}

// GetSecret retrieves an active secret by its ID.
func (db *DB) GetSecret(ctx context.Context, id string) (*SecretRecord, error) {
	query := `
	SELECT ` + secretColumns + `
	FROM secrets
	WHERE id = ? AND deleted_at IS NULL
	`
	row := db.db.QueryRowContext(ctx, query, id)
	return scanSecretRecord(row)
}

// GetSecretByDeleteToken finds a secret by its unique deletion secret token.
func (db *DB) GetSecretByDeleteToken(ctx context.Context, token string) (*SecretRecord, error) {
	query := `
	SELECT ` + secretColumns + `
	FROM secrets
	WHERE delete_token = ? AND deleted_at IS NULL
	`
	row := db.db.QueryRowContext(ctx, query, token)
	return scanSecretRecord(row)
}

// AtomicClaimBurnSecret takes one of a burn secret's views in a single race-free statement. The claim
// that uses the last view also sets deleted_at, so a non-nil DeletedAt tells the caller to shred it.
// If no views are left, or the secret does not exist, returns sql.ErrNoRows.
func (db *DB) AtomicClaimBurnSecret(ctx context.Context, id string) (*SecretRecord, error) {
	query := `
	UPDATE secrets
	SET download_count = download_count + 1,
	    deleted_at = CASE WHEN download_count + 1 >= max_views THEN CURRENT_TIMESTAMP END
	WHERE id = ?
	  AND is_burn_on_read = 1
	  AND download_count < max_views
	  AND deleted_at IS NULL
	RETURNING ` + secretColumns + `
	`
	row := db.db.QueryRowContext(ctx, query, id)
	return scanSecretRecord(row)
}

// IsBurnedSecret checks if a secret with the given ID existed as a burn-on-read secret
// and has already been downloaded or deleted.
func (db *DB) IsBurnedSecret(ctx context.Context, id string) (bool, error) {
	query := `SELECT 1 FROM secrets WHERE id = ? AND is_burn_on_read = 1 AND (deleted_at IS NOT NULL OR download_count > 0)`
	var exists int
	err := db.db.QueryRowContext(ctx, query, id).Scan(&exists)
	if err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return false, nil
		}
		return false, err
	}
	return true, nil
}

// IncrementDownloadCount increments the download counter for a non-burn secret.
func (db *DB) IncrementDownloadCount(ctx context.Context, id string) error {
	query := `UPDATE secrets SET download_count = download_count + 1 WHERE id = ? AND deleted_at IS NULL`
	_, err := db.db.ExecContext(ctx, query, id)
	return err
}

// SecretStats is what the sender's history shows: how often a secret was opened and whether it is gone.
type SecretStats struct {
	Views    int  `json:"views"`
	MaxViews int  `json:"max_views"`
	Gone     bool `json:"gone"`
}

// GetStatsByDeleteTokens returns stats keyed by secret ID for the secrets whose delete tokens the
// caller holds. A secret the GC already removed is simply missing from the map.
func (db *DB) GetStatsByDeleteTokens(ctx context.Context, tokens []string) (map[string]SecretStats, error) {
	stats := map[string]SecretStats{}
	if len(tokens) == 0 {
		return stats, nil
	}
	args := make([]any, len(tokens))
	for i, t := range tokens {
		args[i] = t
	}
	query := `SELECT id, download_count, max_views, deleted_at IS NOT NULL OR expires_at <= CURRENT_TIMESTAMP
	          FROM secrets WHERE delete_token IN (?` + strings.Repeat(",?", len(tokens)-1) + `)`
	rows, err := db.db.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		var st SecretStats
		if err := rows.Scan(&id, &st.Views, &st.MaxViews, &st.Gone); err != nil {
			return nil, err
		}
		stats[id] = st
	}
	return stats, rows.Err()
}

// SoftDeleteByToken marks a secret as deleted using its delete token and returns its storage path.
func (db *DB) SoftDeleteByToken(ctx context.Context, token string) (*SecretRecord, error) {
	query := `
	UPDATE secrets
	SET deleted_at = CURRENT_TIMESTAMP
	WHERE delete_token = ? AND deleted_at IS NULL
	RETURNING ` + secretColumns + `
	`
	row := db.db.QueryRowContext(ctx, query, token)
	return scanSecretRecord(row)
}

// SoftDeleteByID marks a secret as deleted by ID.
func (db *DB) SoftDeleteByID(ctx context.Context, id string) error {
	query := `UPDATE secrets SET deleted_at = CURRENT_TIMESTAMP WHERE id = ? AND deleted_at IS NULL`
	res, err := db.db.ExecContext(ctx, query, id)
	if err != nil {
		return err
	}
	rows, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if rows == 0 {
		return sql.ErrNoRows
	}
	return nil
}

// GetExpiredSecrets returns a batch of secrets ready to be physically purged by the GC worker.
func (db *DB) GetExpiredSecrets(ctx context.Context, limit int) ([]*SecretRecord, error) {
	if limit <= 0 {
		limit = 100
	}
	query := `
	SELECT ` + secretColumns + `
	FROM secrets
	WHERE expires_at <= CURRENT_TIMESTAMP
	   OR (deleted_at IS NOT NULL AND storage_path != '')
	LIMIT ?
	`
	rows, err := db.db.QueryContext(ctx, query, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var records []*SecretRecord
	for rows.Next() {
		s, err := scanSecretRecord(rows)
		if err != nil {
			return nil, err
		}
		records = append(records, s)
	}

	return records, rows.Err()
}

func (db *DB) invalidateUsageCache() {
	db.usageMu.Lock()
	db.usageCacheTime = time.Time{}
	db.usageMu.Unlock()
}

// HardDeleteSecret permanently deletes the secret record from the database.
func (db *DB) HardDeleteSecret(ctx context.Context, id string) error {
	query := `DELETE FROM secrets WHERE id = ?`
	_, err := db.db.ExecContext(ctx, query, id)
	if err == nil {
		db.invalidateUsageCache()
	}
	return err
}

// ClearStoragePath clears the on-disk storage path and preserves the tombstone.
func (db *DB) ClearStoragePath(ctx context.Context, id string) error {
	query := `UPDATE secrets SET storage_path = '', deleted_at = COALESCE(deleted_at, CURRENT_TIMESTAMP) WHERE id = ?`
	_, err := db.db.ExecContext(ctx, query, id)
	if err == nil {
		db.invalidateUsageCache()
	}
	return err
}

// GetTotalStorageUsage calculates the sum of all active secrets in bytes with a 10s TTL cache.
func (db *DB) GetTotalStorageUsage(ctx context.Context) (int64, error) {
	db.usageMu.RLock()
	if time.Since(db.usageCacheTime) < 10*time.Second {
		val := db.cachedUsage
		db.usageMu.RUnlock()
		return val, nil
	}
	db.usageMu.RUnlock()

	db.usageMu.Lock()
	defer db.usageMu.Unlock()

	if time.Since(db.usageCacheTime) < 10*time.Second {
		return db.cachedUsage, nil
	}

	query := `SELECT COALESCE(SUM(size_bytes), 0) FROM secrets WHERE deleted_at IS NULL`
	var total int64
	err := db.db.QueryRowContext(ctx, query).Scan(&total)
	if err == nil {
		db.cachedUsage = total
		db.usageCacheTime = time.Now()
	}
	return total, err
}

type scannable interface {
	Scan(dest ...any) error
}

func scanSecretRecord(s scannable) (*SecretRecord, error) {
	rec := &SecretRecord{}
	var deletedAt sql.NullTime
	var createdAt, expiresAt time.Time

	err := s.Scan(
		&rec.ID,
		&rec.SizeBytes,
		&rec.StoragePath,
		&rec.DeleteToken,
		&rec.UploaderIP,
		&rec.IsBurnOnRead,
		&rec.DownloadCount,
		&createdAt,
		&expiresAt,
		&deletedAt,
		&rec.MaxViews,
		&rec.AllowedIPs,
	)
	if err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return nil, sql.ErrNoRows
		}
		return nil, err
	}

	rec.CreatedAt = createdAt
	rec.ExpiresAt = expiresAt
	if deletedAt.Valid {
		rec.DeletedAt = &deletedAt.Time
	}

	return rec, nil
}

// ExecForTest runs a raw statement; tests use it to age rows without waiting.
func (db *DB) ExecForTest(query string, args ...any) (sql.Result, error) {
	return db.db.Exec(query, args...)
}
