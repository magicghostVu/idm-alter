// The build output (dist/) is the folder Chrome loads, so it needs the manifest and the icons it names next to background.js.
import { copyFileSync, cpSync, mkdirSync } from "node:fs";

mkdirSync("dist", { recursive: true });
copyFileSync("manifest.json", "dist/manifest.json");
cpSync("icons", "dist/icons", { recursive: true });
