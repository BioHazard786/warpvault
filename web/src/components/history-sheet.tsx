import { CopyAction } from "@/components/copy-action"
import { QrAction } from "@/components/qr-action"
import {
  Attachment,
  AttachmentAction,
  AttachmentActions,
  AttachmentContent,
  AttachmentDescription,
  AttachmentMedia,
  AttachmentTitle,
} from "@/components/ui/attachment"
import { Button } from "@/components/ui/button"
import { Empty, EmptyDescription, EmptyHeader, EmptyMedia, EmptyTitle } from "@/components/ui/empty"
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetFooter,
  SheetHeader,
  SheetTitle,
  SheetTrigger,
} from "@/components/ui/sheet"
import { deleteSecret, fetchStats, type Stats } from "@/lib/api"
import { expiresIn } from "@/lib/format"
import { clearHistory, removeHistory, useHistory, type HistoryRecord } from "@/lib/history"
import { IconFlame, IconHistory, IconLock, IconNetwork, IconTrash } from "@tabler/icons-react"
import { useEffect, useState } from "react"

/** Read receipt for one row. `stats` is undefined until loaded; a secret the server no longer
 *  knows has no entry in it. */
function receipt(r: HistoryRecord, stats?: Record<string, Stats>): string {
  if (!stats || !r.deleteToken) return ""
  const s = stats[r.id]
  if (!s) return "gone"
  if (s.gone) return s.max_views && s.views >= s.max_views ? "burned" : "gone"
  if (s.views === 0) return "not opened yet"
  if (s.max_views) return `opened ${s.views}/${s.max_views}`
  return `opened ${s.views}×`
}

function Row({ r, stats }: { r: HistoryRecord; stats?: Record<string, Stats> }) {
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)
  return (
    <Attachment state={error ? "error" : "done"} className="w-full" title={r.id}>
      <AttachmentMedia>
        {r.burn ? <IconFlame /> : r.ipLocked ? <IconNetwork /> : <IconLock />}
      </AttachmentMedia>
      <AttachmentContent>
        <AttachmentTitle className="font-mono">{r.id}</AttachmentTitle>
        <AttachmentDescription className="font-mono tabular-nums">
          {error
            ? `Delete failed · ${error}`
            : [
                r.burn
                  ? (r.maxViews ?? 1) > 1
                    ? `${r.maxViews} views`
                    : "Burn after reading"
                  : "Timed",
                r.ipLocked && "IP locked",
                receipt(r, stats),
                expiresIn(r.expiresAt),
              ]
                .filter(Boolean)
                .join(" · ")}
        </AttachmentDescription>
      </AttachmentContent>
      <AttachmentActions>
        <CopyAction value={r.shareUrl} label={`Copy link for ${r.id}`} />
        <QrAction value={r.shareUrl} label={`QR code for ${r.id}`} />
        <AttachmentAction
          aria-label={`Destroy ${r.id} on the server`}
          title="Destroy now"
          disabled={busy}
          onClick={async () => {
            setBusy(true)
            try {
              if (r.deleteToken) await deleteSecret(r.id, r.deleteToken)
              removeHistory(r.id)
            } catch (e) {
              setError((e as Error).message)
              setBusy(false)
            }
          }}
        >
          <IconTrash />
        </AttachmentAction>
      </AttachmentActions>
    </Attachment>
  )
}

/** Mounted only while the sheet is open, so receipts are fetched each time it opens. */
function Rows({ history }: { history: HistoryRecord[] }) {
  const [stats, setStats] = useState<Record<string, Stats>>()
  const tokens = history
    .map((r) => r.deleteToken)
    .filter(Boolean)
    .join(" ")
  useEffect(() => {
    // receipts are a nicety: if the request fails the rows just don't show them
    fetchStats(tokens.split(" ").filter(Boolean))
      .then(setStats)
      .catch(() => {})
  }, [tokens])
  return history.map((r) => <Row key={r.id} r={r} stats={stats} />)
}

export function HistorySheet() {
  const history = useHistory()
  return (
    <Sheet>
      <SheetTrigger render={<Button variant="ghost" size="icon-sm" aria-label="Secret history" />}>
        <IconHistory />
      </SheetTrigger>
      <SheetContent side="right">
        <SheetHeader>
          <SheetTitle>Your secrets</SheetTitle>
          <SheetDescription>
            Links created in this browser, kept here so you can copy or destroy them. Clearing
            history doesn't delete anything from the server.
          </SheetDescription>
        </SheetHeader>
        <div className="flex flex-1 flex-col gap-2.5 overflow-y-auto px-4">
          {history.length === 0 ? (
            <Empty>
              <EmptyHeader>
                <EmptyMedia variant="icon">
                  <IconHistory />
                </EmptyMedia>
                <EmptyTitle>No secrets from this browser yet</EmptyTitle>
                <EmptyDescription>Links you create will appear here.</EmptyDescription>
              </EmptyHeader>
            </Empty>
          ) : (
            <Rows history={history} />
          )}
        </div>
        {history.length > 0 && (
          <SheetFooter>
            <Button variant="destructive" onClick={clearHistory}>
              <IconTrash data-icon="inline-start" /> Clear history
            </Button>
          </SheetFooter>
        )}
      </SheetContent>
    </Sheet>
  )
}
