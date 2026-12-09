// Pure logic of the extension: no `chrome.*` in here, everything arrives through `Deps`, so Node can test it.
// Rule that matters most: the browser's own download is cancelled ONLY after the app answered 200 with ok:true.
// Anything else (app off, slow, refusing, erroring) leaves the browser download alone.

export const APP_URL = "http://127.0.0.1:49321";

export interface DownloadItem {
  id: number;
  url?: string;
  referrer?: string;
}

export interface Payload {
  v: 1;
  url: string;
  referrer?: string;
  userAgent?: string;
  cookie?: string;
}

export interface Deps {
  enabled: boolean;
  getCookies(url: string): Promise<{ name: string; value: string }[]>;
  fetchFn(
    url: string,
    init: { method: string; headers: Record<string, string>; body: string; signal: AbortSignal },
  ): Promise<{ status: number; json(): Promise<unknown> }>;
  cancel(id: number): Promise<void>;
  erase(id: number): Promise<void>;
  userAgent: string;
  /** How long the app gets to answer; default 3000 ms. */
  timeoutMs?: number;
}

/** Only web links; blob:, data:, file: and the like cannot be fetched by the app. */
export function shouldCapture(item: { url?: string }): boolean {
  const url = item.url ?? "";
  return url.startsWith("http:") || url.startsWith("https:");
}

export function joinCookies(cookies: { name: string; value: string }[]): string {
  return cookies.map((c) => `${c.name}=${c.value}`).join("; ");
}

/** Empty or absent fields are left out. The original `item.url` is sent, not `finalUrl`: the app follows redirects itself. */
export function buildPayload(item: DownloadItem, cookieHeader: string, userAgent: string): Payload {
  const payload: Payload = { v: 1, url: item.url ?? "" };
  if (item.referrer) payload.referrer = item.referrer;
  if (userAgent) payload.userAgent = userAgent;
  if (cookieHeader) payload.cookie = cookieHeader;
  return payload;
}

/** True only when the app took the download AND the browser's copy was cancelled and erased. Never throws. */
export async function handleDownload(item: DownloadItem, deps: Deps): Promise<boolean> {
  try {
    if (!deps.enabled || !shouldCapture(item)) return false;

    let cookieHeader = "";
    try {
      cookieHeader = joinCookies(await deps.getCookies(item.url ?? ""));
    } catch {
      // no cookie is better than no download handed over
    }

    if (!(await appAccepted(item, cookieHeader, deps))) return false;

    await deps.cancel(item.id);
    await deps.erase(item.id);
    return true;
  } catch {
    return false;
  }
}

async function appAccepted(item: DownloadItem, cookieHeader: string, deps: Deps): Promise<boolean> {
  const timeoutMs = deps.timeoutMs ?? 3000;
  const controller = new AbortController();
  let timer: ReturnType<typeof setTimeout> | undefined;
  // the timer both aborts the request and settles the race, so a fetch that ignores the signal cannot hang us
  const timeout = new Promise<never>((_resolve, reject) => {
    timer = setTimeout(() => {
      controller.abort();
      reject(new Error("timeout"));
    }, timeoutMs);
  });
  try {
    const exchange = (async () => {
      const res = await deps.fetchFn(`${APP_URL}/add`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(buildPayload(item, cookieHeader, deps.userAgent)),
        signal: controller.signal,
      });
      if (res.status !== 200) return false;
      const body = (await res.json()) as { ok?: unknown } | null;
      return body?.ok === true;
    })();
    exchange.catch(() => {}); // a late failure after the timeout must not become an unhandled rejection
    return await Promise.race([exchange, timeout]);
  } catch {
    return false;
  } finally {
    clearTimeout(timer);
  }
}
