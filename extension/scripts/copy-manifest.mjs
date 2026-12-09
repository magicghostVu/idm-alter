// The build output (dist/) is the folder Chrome loads, so it needs the manifest next to background.js.
import { copyFileSync, mkdirSync } from "node:fs";

mkdirSync("dist", { recursive: true });
copyFileSync("manifest.json", "dist/manifest.json");
