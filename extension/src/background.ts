// Service worker: wires Chrome's APIs to the pure logic in capture.ts.
import { handleDownload } from "./capture.ts";

const ENABLED_KEY = "enabled";

async function isEnabled(): Promise<boolean> {
  const stored = await chrome.storage.local.get(ENABLED_KEY);
  return stored[ENABLED_KEY] !== false; // on unless switched off
}

async function paintBadge(enabled: boolean): Promise<void> {
  await chrome.action.setBadgeText({ text: enabled ? "" : "OFF" });
}

chrome.downloads.onCreated.addListener(async (item) => {
  const enabled = await isEnabled();
  await handleDownload(item, {
    enabled,
    getCookies: (url) => chrome.cookies.getAll({ url }),
    fetchFn: (url, init) => fetch(url, init),
    cancel: (id) => chrome.downloads.cancel(id),
    erase: async (id) => {
      await chrome.downloads.erase({ id });
    },
    userAgent: navigator.userAgent,
  });
});

chrome.action.onClicked.addListener(async () => {
  const next = !(await isEnabled());
  await chrome.storage.local.set({ [ENABLED_KEY]: next });
  await paintBadge(next);
});

chrome.runtime.onInstalled.addListener(async () => paintBadge(await isEnabled()));
chrome.runtime.onStartup.addListener(async () => paintBadge(await isEnabled()));
