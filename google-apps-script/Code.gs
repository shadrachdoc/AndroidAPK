/**
 * CorpV3 Receipts - Google Drive backend
 * Paste this into a new project at script.google.com while signed in to the
 * company Google account, change KEY, then Deploy > New deployment > Web app
 * (Execute as: Me, Who has access: Anyone). Put the URL + KEY into the app.
 * After pasting a new version: Deploy > Manage deployments > Edit > Version: New version > Deploy.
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
      case 'tree':   return out(tree(req));
      case 'move':   return out(move(req));
      case 'appinfo':     return out(appinfo(req));
      case 'apkStart':    return out(apkStart(req));
      case 'apkChunk':    return out(apkChunk(req));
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

/**
 * Everything in the shared folder as one list (light sync). Skips Reports and App.
 * Small .json files (business cards) are returned with their text so phones never download them.
 */
function tree(req) {
  const root = folder([], true);
  const files = [];
  function walk(f, prefix, depth) {
    const it = f.getFiles();
    while (it.hasNext()) {
      const x = it.next();
      if (x.isTrashed()) continue;
      const e = { p: prefix + x.getName(), id: x.getId(), size: x.getSize() };
      if (/\.json$/i.test(x.getName()) && x.getSize() < 20000) e.text = x.getBlob().getDataAsString();
      files.push(e);
    }
    if (depth >= 3) return;
    const sub = f.getFolders();
    while (sub.hasNext()) {
      const d = sub.next();
      if (d.isTrashed()) continue;
      const n = d.getName();
      if (depth === 0 && (n === 'Reports' || n === 'App' || n === '_tmp')) continue;
      walk(d, prefix + n + '/', depth + 1);
    }
  }
  walk(root, '', 0);
  return { ok: true, files: files };
}

/** Rename and/or move a file: from path+name to newPath+newName (keeps _2 rule on clashes). */
function move(req) {
  const lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try {
    const src = folder(req.path, false);
    if (!src) return { ok: false, error: 'Folder not found in Drive' };
    const found = live(src, req.name);
    if (!found.length) return { ok: false, error: 'File not found in Drive: ' + req.name };
    const file = found[0];
    const dest = folder(req.newPath, true);
    let name = req.newName;
    const dot = name.lastIndexOf('.');
    const base = dot > 0 ? name.slice(0, dot) : name;
    const ext = dot > 0 ? name.slice(dot) : '';
    let n = 2;
    while (live(dest, name).filter(function (x) { return x.getId() !== file.getId(); }).length) {
      name = base + '_' + n + ext; n++;
    }
    file.setName(name);
    if (dest.getId() !== src.getId()) file.moveTo(dest);
    return { ok: true, name: name };
  } finally {
    lock.releaseLock();
  }
}

/** Newest app file in "CorpV3 Receipts/App", named like CorpV3-Receipts-v1.4-5.apk (5 = version code). */
function appinfo(req) {
  const f = folder(['App'], true);
  let best = null;
  const it = f.getFiles();
  while (it.hasNext()) {
    const x = it.next();
    if (x.isTrashed()) continue;
    const m = /-v([\d.]+)-(\d+)\.apk$/i.exec(x.getName());
    if (!m) continue;
    const code = parseInt(m[2], 10);
    if (!best || code > best.code) best = { code: code, version: m[1], file: x };
  }
  if (!best) return { ok: true, found: false };
  // Phones download it straight from Drive, so the link must work without signing in.
  try { best.file.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW); } catch (e) {}
  return { ok: true, found: true, code: best.code, version: best.version, id: best.file.getId(),
           name: best.file.getName(), size: best.file.getSize() };
}

/** Big files (new app versions) go to Drive in pieces, without the script ever holding the whole file. */
function apkStart(req) {
  const f = folder(['App'], true);
  const resp = UrlFetchApp.fetch('https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable', {
    method: 'post',
    contentType: 'application/json; charset=UTF-8',
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
               'X-Upload-Content-Type': 'application/vnd.android.package-archive',
               'X-Upload-Content-Length': String(req.size) },
    payload: JSON.stringify({ name: req.name, parents: [f.getId()] }),
    muteHttpExceptions: true,
  });
  const loc = resp.getHeaders()['Location'] || resp.getHeaders()['location'];
  if (!loc) return { ok: false, error: 'Drive refused the upload: ' + resp.getResponseCode() + ' ' + resp.getContentText() };
  return { ok: true, session: loc };
}

function apkChunk(req) {
  const bytes = Utilities.base64Decode(req.data);
  const end = req.offset + bytes.length - 1;
  const resp = UrlFetchApp.fetch(req.session, {
    method: 'put',
    contentType: 'application/octet-stream',
    headers: { 'Content-Range': 'bytes ' + req.offset + '-' + end + '/' + req.size },
    payload: bytes,
    muteHttpExceptions: true,
  });
  const code = resp.getResponseCode();
  if (code === 308) return { ok: true, done: false };
  if (code === 200 || code === 201) return { ok: true, done: true, id: JSON.parse(resp.getContentText()).id };
  return { ok: false, error: 'Upload piece failed: ' + code + ' ' + resp.getContentText() };
}

/** Never called by the app: run it once from the editor (select it, press Run) if Google asks for permission again. */
function authorize() {
  DriveApp.getRootFolder();
  UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/about?fields=user', {
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true });
}
