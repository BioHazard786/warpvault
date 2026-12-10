/** Server limits from GET /api/info; read at runtime so the UI always matches the server's config. */
export type Info = {
  version: string
  max_secret_size_mb: number
  allowed_expiries: string[]
  default_expiry: string
  auth_required: boolean
  /** the caller's address as the server sees it; IP-locked secrets are checked against this */
  client_ip: string
  /** most views a secret can allow */
  max_views: number
}

/** Answer to storing a blob (POST /api/vault). */
export type Created = {
  id: string
  url: string
  delete_url: string
  delete_token: string
  size_bytes: number
  created_at: string
  expires_at: string
  /** has a view limit: destroyed on its last view */
  burn: boolean
  /** 0 when only the expiry limits it */
  max_views: number
  ip_locked: boolean
}

/** Public details of a secret, from GET /api/vault/{id}. Reading them never burns it. */
export type Meta = {
  id: string
  size_bytes: number
  burn: boolean
  passphrase: boolean
  expires_at: string
  /** views before it is destroyed; 0 = no view limit */
  views_left: number
  ip_locked: boolean
  /** false when the sender locked it to addresses this browser isn't on: opening would be refused */
  ip_allowed: boolean
  /** set only when ip_allowed is false: the address the server saw */
  client_ip?: string
}

/** What a sender learns about their own secret, keyed by ID in fetchStats. */
export type Stats = { views: number; max_views: number; gone: boolean }

/** Refused because the secret is locked to other IP addresses (403); nothing was used up. */
export class IpLockedError extends Error {
  clientIp: string
  constructor(clientIp: string) {
    super(
      `This secret can only be opened from other networks. You are connecting from ${clientIp || "an unknown address"}.`,
    )
    this.clientIp = clientIp
  }
}

/** Error text from a JSON `{error}` body, else plain text, else the status. */
async function errorText(res: Response): Promise<string> {
  const text = (await res.text().catch(() => "")).trim()
  try {
    return JSON.parse(text).error || `HTTP ${res.status}`
  } catch {
    return text || `HTTP ${res.status}`
  }
}

export async function fetchInfo(): Promise<Info> {
  const res = await fetch("/api/info", { headers: { Accept: "application/json" } })
  if (!res.ok) throw new Error(`Server returned HTTP ${res.status}`)
  return res.json()
}

export type CreateOpts = {
  expiry: string
  /** view limit, "" for none */
  views: string
  /** comma-separated IPs or CIDR ranges, "" for no lock */
  ips: string
  token: string
}

/** Store an encrypted blob. */
export async function createSecret(
  blob: Uint8Array<ArrayBuffer>,
  { expiry, views, ips, token }: CreateOpts,
): Promise<Created> {
  const q = new URLSearchParams({ expiry })
  if (views) q.set("views", views)
  if (ips.trim()) q.set("ip", ips.trim())
  const res = await fetch(`/api/vault?${q}`, {
    method: "POST",
    headers: { Accept: "application/json", ...(token ? { "X-Auth-Token": token } : {}) },
    body: new Blob([blob]),
  })
  if (res.status === 401) throw new Error("Wrong or missing upload token")
  if (!res.ok) throw new Error(await errorText(res))
  return res.json()
}

/** The secret's details, or the HTTP status when it's gone (410) or unknown/expired (404). */
export async function fetchMeta(id: string): Promise<Meta | number> {
  const res = await fetch(`/api/vault/${encodeURIComponent(id)}`, {
    headers: { Accept: "application/json" },
  })
  if (res.status === 404 || res.status === 410) return res.status
  if (!res.ok) throw new Error(await errorText(res))
  return res.json()
}

/** Download the blob. A burn-after-reading secret is destroyed on the server by this call, so the caller
 *  must keep the bytes until decryption succeeds. Returns the HTTP status when it's gone (410) or unknown (404).
 *  Throws IpLockedError when the secret is locked to other addresses. */
export async function openSecret(
  id: string,
): Promise<{ blob: Uint8Array<ArrayBuffer>; destroyed: boolean } | number> {
  const res = await fetch(`/api/vault/${encodeURIComponent(id)}/open`, { method: "POST" })
  if (res.status === 404 || res.status === 410) return res.status
  if (res.status === 403) {
    const body = await res.json().catch(() => ({}))
    throw new IpLockedError(body.client_ip ?? "")
  }
  if (!res.ok) throw new Error(await errorText(res))
  // the server says whether this was the last view: another reader may have opened it since the page loaded
  const destroyed = res.headers.get("X-Burn-Destroyed") === "true"
  return { blob: new Uint8Array(await res.arrayBuffer()), destroyed }
}

/** Delete early with the token from the create response. Already gone (404/410) counts as success. */
export async function deleteSecret(id: string, token: string): Promise<void> {
  const res = await fetch(`/api/vault/${encodeURIComponent(id)}`, {
    method: "DELETE",
    headers: { "X-Delete-Token": token },
  })
  if (!res.ok && res.status !== 404 && res.status !== 410) throw new Error(await errorText(res))
}

/** Used by the /d/{token} page. Resolves to whether something was actually destroyed. */
export async function destroyByToken(token: string): Promise<boolean> {
  const res = await fetch(`/api/destroy/${encodeURIComponent(token)}`, { method: "POST" })
  if (res.status === 404) return false
  if (!res.ok) throw new Error(await errorText(res))
  return true
}

/** View counts keyed by secret ID, for the secrets whose delete tokens we hold. A secret the server
 *  no longer knows has no entry. */
export async function fetchStats(tokens: string[]): Promise<Record<string, Stats>> {
  const res = await fetch("/api/vault/stats", {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: JSON.stringify({ tokens }),
  })
  if (!res.ok) throw new Error(await errorText(res))
  return res.json()
}
