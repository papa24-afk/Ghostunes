// Renders build/icon.svg into the app icons: PNGs (window, favicon, sidebar), a multi-size Windows .ico
// (exe + installer) and a 1024px PNG for macOS. Run with Electron: npx electron scripts/make-app-icons.cjs
const { app, BrowserWindow } = require('electron');
const fs = require('fs');
const path = require('path');

const root = path.join(__dirname, '..');
const svg = fs.readFileSync(path.join(root, 'build', 'icon.svg'), 'utf8');

async function render(size) {
  const win = new BrowserWindow({ width: size, height: size, show: false, transparent: true, frame: false, useContentSize: true, webPreferences: { offscreen: true } });
  const html = `<html><body style="margin:0;background:transparent;overflow:hidden"><img src="icon.svg" style="width:${size}px;height:${size}px;display:block"></body></html>`;
  const page = path.join(root, 'build', `.render-${size}.html`);
  fs.writeFileSync(page, html);
  try {
    await win.loadFile(page);
  } finally {
    fs.rmSync(page, { force: true });
  }
  await new Promise(r => setTimeout(r, 300));
  const img = await win.webContents.capturePage({ x: 0, y: 0, width: size, height: size });
  win.destroy();
  return img.resize({ width: size, height: size, quality: 'best' }).toPNG();
}

// ICO with embedded PNGs (supported by Windows Vista and later).
function ico(pngs) {
  const header = Buffer.alloc(6);
  header.writeUInt16LE(0, 0); header.writeUInt16LE(1, 2); header.writeUInt16LE(pngs.length, 4);
  const entries = [];
  let offset = 6 + 16 * pngs.length;
  for (const { size, data } of pngs) {
    const e = Buffer.alloc(16);
    e[0] = size >= 256 ? 0 : size; e[1] = size >= 256 ? 0 : size; e[2] = 0; e[3] = 0;
    e.writeUInt16LE(1, 4); e.writeUInt16LE(32, 6); e.writeUInt32LE(data.length, 8); e.writeUInt32LE(offset, 12);
    entries.push(e);
    offset += data.length;
  }
  return Buffer.concat([header, ...entries, ...pngs.map(p => p.data)]);
}

app.disableHardwareAcceleration();
// Render at exactly 1 pixel per CSS pixel, whatever the screen's display scaling is.
app.commandLine.appendSwitch('force-device-scale-factor', '1');
app.whenReady().then(async () => {
  // Render once, large, and scale down (tiny windows don't render reliably; downscaling is sharper anyway).
  const { nativeImage } = require('electron');
  // 512 fits on any screen (a window can't be taller than the display, which would squash the render).
  const master = nativeImage.createFromBuffer(await render(512));
  if (master.getSize().width !== 512 || master.getSize().height !== 512) throw new Error('render was not 512x512: ' + JSON.stringify(master.getSize()));
  const at = (size) => master.resize({ width: size, height: size, quality: 'best' }).toPNG();
  const sizes = [16, 24, 32, 48, 64, 128, 256];
  const pngs = sizes.map(size => ({ size, data: at(size) }));
  const big = at(512);
  const huge = master.toPNG(); // 512px: enough for the Windows .ico/installer and macOS

  fs.writeFileSync(path.join(root, 'build', 'icon.ico'), ico(pngs));
  fs.writeFileSync(path.join(root, 'build', 'icon.png'), huge);
  fs.writeFileSync(path.join(root, 'public', 'favicon.ico'), ico(pngs.filter(p => p.size <= 64)));
  for (const dir of ['public', path.join('src', 'assets')]) {
    fs.writeFileSync(path.join(root, dir, 'icon.png'), big);
    fs.writeFileSync(path.join(root, dir, 'icon.svg'), svg);
  }
  console.log('icons written:', ['build/icon.ico', 'build/icon.png', 'public/favicon.ico', 'public/icon.png', 'public/icon.svg', 'src/assets/icon.png', 'src/assets/icon.svg'].join(', '));
  app.quit();
});
