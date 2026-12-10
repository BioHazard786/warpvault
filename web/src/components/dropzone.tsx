import {
  Empty,
  EmptyContent,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@/components/ui/empty"
import { Kbd } from "@/components/ui/kbd"
import { toast } from "@/components/ui/toast"
import { cn } from "@/lib/utils"
import { readTree, zipFiles, type ZipEntry } from "@/lib/zip"
import { IconArrowUp } from "@tabler/icons-react"
import { useRef, useState } from "react"

/** Dashed drop target; the whole thing is a <label> so it works with keyboard and screen readers too.
 *  A secret holds one file, so several files or a folder arrive as one zip, built on this device. */
export function Dropzone({
  onFile,
  hints,
  maxBytes,
}: {
  onFile: (file: File) => void
  /** chips under the text, e.g. "up to 10 files" */
  hints: string[]
  /** size limit, used to refuse absurdly large folders before reading them */
  maxBytes: number
}) {
  const [over, setOver] = useState(false)
  const [zipping, setZipping] = useState(false)
  const depth = useRef(0)

  /** files: plain dropped/picked files; folders: dropped directory entries. */
  const take = async (files: File[], folders: FileSystemEntry[]) => {
    if (files.length === 1 && !folders.length) return onFile(files[0])
    const name = files.length === 0 && folders.length === 1 ? `${folders[0].name}.zip` : "files.zip"
    const fail = (description: string) =>
      toast.add({ type: "error", title: `Couldn't zip into ${name}`, description })
    setZipping(true)
    try {
      const entries: ZipEntry[] = files.map((file) => ({ path: file.name, file }))
      for (const dir of folders) entries.push(...(await readTree(dir)))
      if (!entries.length) return fail("Nothing to zip: the folder is empty.")
      // zipping happens in memory; past 10x the limit nothing real compresses enough to fit
      if (entries.reduce((sum, e) => sum + e.file.size, 0) > maxBytes * 10)
        return fail("That is far over the size limit.")
      onFile(await zipFiles(entries, name))
    } catch (e) {
      fail((e as Error).message)
    } finally {
      setZipping(false)
    }
  }
  return (
    <label
      data-over={over || undefined}
      className={cn(
        "group/drop relative flex min-h-64 cursor-pointer rounded-2xl border-2 border-dashed border-input transition-colors",
        "hover:border-ring hover:bg-muted/40 focus-within:border-ring focus-within:ring-3 focus-within:ring-ring/50",
        "data-over:border-foreground data-over:bg-muted/60",
      )}
      onDragEnter={(e) => {
        e.preventDefault()
        depth.current++
        setOver(true)
      }}
      onDragLeave={() => {
        if (--depth.current <= 0) setOver(false)
      }}
      onDragOver={(e) => e.preventDefault()}
      onDrop={(e) => {
        e.preventDefault()
        depth.current = 0
        setOver(false)
        // entries must be read now: the browser empties the DataTransfer when this handler returns
        const files: File[] = []
        const folders: FileSystemEntry[] = []
        for (const item of e.dataTransfer.items) {
          const entry = item.webkitGetAsEntry?.()
          if (entry?.isDirectory) folders.push(entry)
          else {
            const file = item.getAsFile()
            if (file) files.push(file)
          }
        }
        if (files.length || folders.length) void take(files, folders)
      }}
    >
      <Empty>
        <EmptyHeader>
          <EmptyMedia
            variant="icon"
            className="size-11 rounded-xl transition-transform group-hover/drop:-translate-y-0.5 group-data-over/drop:-translate-y-1 group-data-over/drop:bg-foreground group-data-over/drop:text-background"
          >
            <IconArrowUp className="size-5" />
          </EmptyMedia>
          <EmptyTitle className="text-base">
            {zipping
              ? "Zipping…"
              : over
                ? "Release to encrypt"
                : "Drop files or a folder to encrypt"}
          </EmptyTitle>
          <EmptyDescription>
            or click to browse. Several files or a folder become one zip. It is all encrypted in
            your browser before it leaves your device.
          </EmptyDescription>
        </EmptyHeader>
        <EmptyContent className="flex-row justify-center font-mono text-xs text-muted-foreground">
          {hints.map((h) => (
            <Kbd key={h}>{h}</Kbd>
          ))}
        </EmptyContent>
      </Empty>
      <input
        type="file"
        multiple
        className="sr-only"
        disabled={zipping}
        onChange={(e) => {
          const files = [...(e.target.files ?? [])]
          e.target.value = "" // allow picking the same file again later
          if (files.length) void take(files, [])
        }}
      />
    </label>
  )
}
