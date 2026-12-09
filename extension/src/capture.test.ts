import assert from "node:assert/strict";
import { test } from "node:test";
import { buildPayload, handleDownload, joinCookies, shouldCapture, type Deps } from "./capture.ts";

const item = { id: 7, url: "https://h.example/f.zip?t=1", referrer: "https://r.example/page" };

type Fetch = Deps["fetchFn"];

/** Deps whose every call is recorded; override only what a test is about. */
function makeDeps(over: Partial<Deps> = {}) {
  const calls = { fetch: [] as { url: string; init: Parameters<Fetch>[1] }[], cancel: [] as number[], erase: [] as number[] };
  const deps: Deps = {
    enabled: true,
    getCookies: async () => [{ name: "sid", value: "1" }, { name: "k", value: "v" }],
    fetchFn: async (url, init) => {
      calls.fetch.push({ url, init });
      return { status: 200, json: async () => ({ ok: true, id: "1" }) };
    },
    cancel: async (id) => { calls.cancel.push(id); },
    erase: async (id) => { calls.erase.push(id); },
    userAgent: "UA/1",
    ...over,
  };
  return { deps, calls };
}

const answer = (status: number, body: unknown): Fetch => async () => ({ status, json: async () => body });

test("shouldCapture accepts http and https only", () => {
  assert.equal(shouldCapture({ url: "https://a/b" }), true);
  assert.equal(shouldCapture({ url: "http://a/b" }), true);
  for (const url of ["blob:https://a/uuid", "data:text/plain,hi", "file:///x", "ftp://x", "", undefined]) {
    assert.equal(shouldCapture({ url }), false, String(url));
  }
});

test("joinCookies joins name=value pairs", () => {
  assert.equal(joinCookies([{ name: "a", value: "b" }, { name: "c", value: "d" }]), "a=b; c=d");
  assert.equal(joinCookies([]), "");
});

test("buildPayload omits empty fields and carries the protocol version", () => {
  assert.deepEqual(buildPayload({ id: 1, url: "https://a/b" }, "", ""), { v: 1, url: "https://a/b" });
  assert.deepEqual(buildPayload({ id: 1, url: "https://a/b", referrer: "" }, "", "UA/1"), { v: 1, url: "https://a/b", userAgent: "UA/1" });
  assert.deepEqual(
    buildPayload({ id: 1, url: "https://a/b", referrer: "https://r/" }, "a=b", "UA/1"),
    { v: 1, url: "https://a/b", referrer: "https://r/", userAgent: "UA/1", cookie: "a=b" },
  );
});

test("handleDownload hands the download to the app, then cancels and erases it", async () => {
  const { deps, calls } = makeDeps();
  assert.equal(await handleDownload(item, deps), true);
  assert.deepEqual(calls.cancel, [7]);
  assert.deepEqual(calls.erase, [7]);
  assert.equal(calls.fetch.length, 1);
  const { url, init } = calls.fetch[0]!;
  assert.equal(url, "http://127.0.0.1:49321/add");
  assert.equal(init.method, "POST");
  assert.equal(init.headers["Content-Type"], "application/json");
  assert.deepEqual(JSON.parse(init.body), {
    v: 1, url: item.url, referrer: item.referrer, userAgent: "UA/1", cookie: "sid=1; k=v",
  });
});

test("app off: the browser keeps its download", async () => {
  const { deps, calls } = makeDeps({ fetchFn: async () => { throw new TypeError("Failed to fetch"); } });
  assert.equal(await handleDownload(item, deps), false);
  assert.deepEqual([calls.cancel, calls.erase], [[], []]);
});

test("app too slow: gives up after timeoutMs and the browser keeps its download", async () => {
  const hang: Fetch = (_url, init) => new Promise((_resolve, reject) => {
    init.signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")));
  });
  const { deps, calls } = makeDeps({ fetchFn: hang, timeoutMs: 20 });
  const started = Date.now();
  assert.equal(await handleDownload(item, deps), false);
  assert.ok(Date.now() - started < 500, `took ${Date.now() - started} ms`);
  assert.deepEqual([calls.cancel, calls.erase], [[], []]);
});

test("a fetch that ignores the abort signal still cannot hang the handler", async () => {
  const { deps, calls } = makeDeps({ fetchFn: () => new Promise(() => {}), timeoutMs: 20 });
  assert.equal(await handleDownload(item, deps), false);
  assert.deepEqual([calls.cancel, calls.erase], [[], []]);
});

for (const [name, fetchFn] of [
  ["HTTP 403", answer(403, {})],
  ["HTTP 500", answer(500, { ok: false })],
  ["ok:false with HTTP 200", answer(200, { ok: false, error: "no" })],
  ["a reply that is not JSON", async () => ({ status: 200, json: async () => { throw new SyntaxError("x"); } })],
  ["ok as a string", answer(200, { ok: "true" })],
] as [string, Fetch][]) {
  test(`${name}: nothing is cancelled`, async () => {
    const { deps, calls } = makeDeps({ fetchFn });
    assert.equal(await handleDownload(item, deps), false);
    assert.deepEqual([calls.cancel, calls.erase], [[], []]);
  });
}

test("switched off: no request at all", async () => {
  const { deps, calls } = makeDeps({ enabled: false });
  assert.equal(await handleDownload(item, deps), false);
  assert.equal(calls.fetch.length, 0);
});

test("blob: URLs are not sent", async () => {
  const { deps, calls } = makeDeps();
  assert.equal(await handleDownload({ id: 2, url: "blob:https://a/uuid" }, deps), false);
  assert.equal(calls.fetch.length, 0);
});

test("cookies failing: the download is still handed over, without a cookie", async () => {
  const { deps, calls } = makeDeps({ getCookies: async () => { throw new Error("no permission"); } });
  assert.equal(await handleDownload(item, deps), true);
  assert.equal("cookie" in JSON.parse(calls.fetch[0]!.init.body), false);
});

test("cancel failing: reports false and does not erase", async () => {
  const { deps, calls } = makeDeps({ cancel: async () => { throw new Error("already gone"); } });
  assert.equal(await handleDownload(item, deps), false);
  assert.deepEqual(calls.erase, []);
});
