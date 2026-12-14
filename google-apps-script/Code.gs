/**
 * CorpV3 Receipts - Google Drive backend
 * Paste this into a new project at script.google.com while signed in to the
 * company Google account, change KEY, then Deploy > New deployment > Web app
 * (Execute as: Me, Who has access: Anyone). Put the URL + KEY into the app.
 */
const KEY = 'CHANGE-ME-to-your-own-secret';
const ROOT_NAME = 'CorpV3 Receipts';

function doGet() {
  return out({ ok: true, app: 'CorpV3 Receipts' });
}

function doPost(e) {
  try {
    const req = JSON.parse(e.postData.contents);
    if (req.key !== KEY) return out({ ok: false, error: 'Wrong secret key. Check the key in the app settings.' });
    switch (req.action) {
      case 'ping':   return out({ ok: true, account: Session.getEffectiveUser().getEmail() });
      case 'upload': return out(upload(req));
      case 'list':   return out(list(req));
      case 'get':    return out(getFile(req));
      case 'trash':  return out(trash(req));
    }
    return out({ ok: false, error: 'Unknown action' });
  } catch (err) {
    return out({ ok: false, error: String(err) });
  }
}

function out(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

/** Folder "CorpV3 Receipts/<path...>" in My Drive. */
function folder(path, create) {
  let f = DriveApp.getRootFolder();
  const parts = [ROOT_NAME].concat(path || []);
  for (const p of parts) {
    const it = f.getFoldersByName(p);
    if (it.hasNext()) f = it.next();
    else if (create) f = f.createFolder(p);
    else return null;
  }
  return f;
}

/** Files with this name in the folder, ignoring anything already in the Bin. */
function live(f, name) {
  const out = [];
  const it = f.getFilesByName(name);
  while (it.hasNext()) { const x = it.next(); if (!x.isTrashed()) out.push(x); }
  return out;
}

function upload(req) {
  const lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try {
    const f = folder(req.path, true);
    const bytes = Utilities.base64Decode(req.data);
    let name = req.name;
    const dot = name.lastIndexOf('.');
    const base = dot > 0 ? name.slice(0, dot) : name;
    const ext = dot > 0 ? name.slice(dot) : '';
    if (req.overwrite) {
      live(f, name).forEach(function (x) { x.setTrashed(true); });
    } else {
      // Same upload retried after a dropped connection -> don't duplicate it.
      const same = live(f, name).filter(function (x) { return x.getSize() === bytes.length; });
      if (same.length) return { ok: true, id: same[0].getId(), name: name };
      let n = 2;
      while (live(f, name).length) { name = base + '_' + n + ext; n++; }
    }
    const file = f.createFile(Utilities.newBlob(bytes, req.mime || 'application/pdf', name));
    return { ok: true, id: file.getId(), name: name };
  } finally {
    lock.releaseLock();
  }
}

function list(req) {
  const f = folder(req.path, false);
  const files = [];
  if (f) {
    const it = f.getFiles();
    while (it.hasNext()) {
      const x = it.next();
      if (x.isTrashed()) continue;
      files.push({ id: x.getId(), name: x.getName(), size: x.getSize() });
    }
  }
  return { ok: true, files: files };
}

function getFile(req) {
  const file = DriveApp.getFileById(req.id);
  return { ok: true, name: file.getName(), data: Utilities.base64Encode(file.getBlob().getBytes()) };
}

function trash(req) {
  const f = folder(req.path, false);
  if (f) {
    live(f, req.name).forEach(function (x) { x.setTrashed(true); });
  }
  return { ok: true };
}
