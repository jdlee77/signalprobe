// Reading the Drive Library: a folder of raw drive ZIPs ("Share raw data" from Signal Probe), or
// unzipped drive folders. Nothing is copied or kept: files are read only when a drive is opened.
//
// A drive's review (Excluded Drive, docs/adr/0006) is a small note beside its file:
// "<zip name>.review.json", or "review.json" inside an unzipped drive folder. The viewer writes it
// only when the folder was opened with "Open Drive Library folder" and the person allows editing.
'use strict';

const Library = (() => {
  // ---- ZIP reading (stored or deflated entries; the phone writes both) ----

  async function readZipIndex(file) {
    const tailLen = Math.min(file.size, 65557);
    const tail = new DataView(await file.slice(file.size - tailLen).arrayBuffer());
    let eocd = -1;
    for (let i = tailLen - 22; i >= 0; i--) {
      if (tail.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) throw new Error('not a ZIP file');
    const count = tail.getUint16(eocd + 10, true);
    const cdSize = tail.getUint32(eocd + 12, true);
    const cdOffset = tail.getUint32(eocd + 16, true);
    const cd = new DataView(await file.slice(cdOffset, cdOffset + cdSize).arrayBuffer());
    const entries = new Map();
    let p = 0;
    for (let n = 0; n < count && p + 46 <= cd.byteLength; n++) {
      if (cd.getUint32(p, true) !== 0x02014b50) break;
      const method = cd.getUint16(p + 10, true);
      const csize = cd.getUint32(p + 20, true);
      const usize = cd.getUint32(p + 24, true);
      const nameLen = cd.getUint16(p + 28, true);
      const extraLen = cd.getUint16(p + 30, true);
      const commentLen = cd.getUint16(p + 32, true);
      const offset = cd.getUint32(p + 42, true);
      const name = new TextDecoder().decode(new Uint8Array(cd.buffer, cd.byteOffset + p + 46, nameLen));
      entries.set(name, { method, csize, usize, offset });
      p += 46 + nameLen + extraLen + commentLen;
    }
    return entries;
  }

  async function readZipEntry(file, e) {
    const head = new DataView(await file.slice(e.offset, e.offset + 30).arrayBuffer());
    const start = e.offset + 30 + head.getUint16(26, true) + head.getUint16(28, true);
    const blob = file.slice(start, start + e.csize);
    if (e.method === 0) return new Uint8Array(await blob.arrayBuffer());
    if (e.method === 8) {
      const stream = blob.stream().pipeThrough(new DecompressionStream('deflate-raw'));
      return new Uint8Array(await new Response(stream).arrayBuffer());
    }
    throw new Error('unsupported ZIP compression (method ' + e.method + ')');
  }

  // ---- Drives ----

  // A drive from a ZIP file. Files may sit at the top of the ZIP or inside one folder.
  async function driveFromZip(file, path) {
    let entries;
    try { entries = await readZipIndex(file); } catch (_) { return null; }
    const find = (base) => {
      for (const [name, e] of entries) if (name === base || name.endsWith('/' + base)) return e;
      return null;
    };
    const ticks = find('ticks.jsonl');
    if (!ticks) return null;
    const read = async (base) => {
      const e = find(base);
      return e ? new TextDecoder().decode(await readZipEntry(file, e)) : null;
    };
    return makeDrive(path, file.name, ticks.usize, file.size, file.lastModified, read);
  }

  // A ZIP is either one drive or a bundle of drive ZIPs (for example a set of drives shared as one
  // download). A bundle's drives can be read but their notes can't be written.
  async function drivesFromZip(file, path) {
    const one = await driveFromZip(file, path);
    if (one) return [one];
    let entries;
    try { entries = await readZipIndex(file); } catch (_) { return []; }
    const drives = [];
    for (const [name, e] of entries) {
      if (!/\.zip$/i.test(name) || name.split('/').some((part) => part.startsWith('.') || part === '__MACOSX')) continue;
      const inner = new File([await readZipEntry(file, e)], name.split('/').pop(), { lastModified: file.lastModified });
      const d = await driveFromZip(inner, path + '/' + name);
      if (d) drives.push(d);
    }
    return drives;
  }

  // A drive from an unzipped folder holding ticks.jsonl.
  async function driveFromFolder(files, path, folderName) {
    const read = async (base) => (files[base] ? await files[base].text() : null);
    return makeDrive(path, folderName, files['ticks.jsonl'].size, files['ticks.jsonl'].size, files['ticks.jsonl'].lastModified, read);
  }

  async function makeDrive(path, fileName, ticksBytes, size, modified, read) {
    let meta = null;
    try { meta = JSON.parse((await read('meta.json')) || 'null'); } catch (_) { /* older drives have none */ }
    const runName = Rules.runNameIn(fileName) || Rules.runNameIn(path) || fileName.replace(/\.zip$/i, '');
    const label = meta && typeof meta.name === 'string' && meta.name.trim() ? meta.name.trim() : null;
    // Roughly 2.4 KB per recorded second when meta.json has no length.
    const seconds = meta && meta.durationSec ? meta.durationSec : Math.round(ticksBytes / 2450);
    return {
      id: path,
      path,
      fileName,
      runName,
      label,
      name: label || 'Drive ' + Rules.startedText(runName),
      started: Rules.startedText(runName),
      seconds,
      estimated: !(meta && meta.durationSec),
      // Saved by the phone's auto-save while still recording (app 0.11.0): the ISO time, else null.
      // The drive may end early here; the ZIP saved at Stop replaces it under the same name.
      partialSavedAt: meta && meta.recording && meta.recording.inProgress ? String(meta.recording.savedAt || '') : null,
      size,
      modified,
      read,
      review: null,   // the drive's review note, if there is one
      place: null,    // where its note can be written: { dir, noteName, root }, or null (read-only)
    };
  }

  // Walks a folder picked with the File System Access API (Edge, Chrome).
  async function fromDirectoryHandle(dir, onProgress) {
    const drives = [];
    async function walk(handle, path, depth) {
      const files = {};
      const subdirs = [];
      for await (const entry of handle.values()) {
        if (entry.kind === 'file') files[entry.name] = entry;
        else if (depth < 4 && !entry.name.startsWith('.')) subdirs.push(entry);
      }
      const notes = await readNotes(Object.entries(files).filter(([n]) => isNote(n)), async (h) => h.getFile());
      if (files['ticks.jsonl']) {
        const got = {};
        for (const n of ['ticks.jsonl', 'meta.json', 'device.json']) if (files[n]) got[n] = await files[n].getFile();
        const d = await driveFromFolder(got, path, handle.name);
        if (d) { attachNote(d, notes, FOLDER_NOTE); d.place = { dir: handle, noteName: FOLDER_NOTE, root: dir }; drives.push(d); }
      }
      for (const [name, h] of Object.entries(files)) {
        if (!/\.zip$/i.test(name)) continue;
        const found = await drivesFromZip(await h.getFile(), path + '/' + name);
        if (found.length === 1 && found[0].fileName === name) {
          const d = found[0];
          attachNote(d, notes, noteNameFor(name));
          d.place = { dir: handle, noteName: d.review && d.review.__file || noteNameFor(name), root: dir };
        }
        for (const d of found) { drives.push(d); onProgress && onProgress(drives.length); }
      }
      for (const s of subdirs) await walk(s, path + '/' + s.name, depth + 1);
    }
    await walk(dir, dir.name, 0);
    return drives;
  }

  // Files from a folder <input webkitdirectory>, a plain file picker, or drag and drop.
  async function fromFiles(fileList, onProgress) {
    const drives = [];
    const folders = new Map();
    const notesByDir = new Map();   // notes can be read from a folder picked this way, not written
    for (const f of fileList) {
      const path = f.webkitRelativePath || f.name;
      if (/\.zip$/i.test(f.name)) {
        for (const d of await drivesFromZip(f, path)) { drives.push(d); onProgress && onProgress(drives.length); }
      } else if (isNote(f.name)) {
        const dir = path.includes('/') ? path.slice(0, path.lastIndexOf('/')) : '';
        if (!notesByDir.has(dir)) notesByDir.set(dir, []);
        notesByDir.get(dir).push([f.name, f]);
      } else if (['ticks.jsonl', 'meta.json', 'device.json'].includes(f.name) && path.includes('/')) {
        const dir = path.slice(0, path.lastIndexOf('/'));
        if (!folders.has(dir)) folders.set(dir, {});
        folders.get(dir)[f.name] = f;
      }
    }
    for (const [dir, files] of folders) {
      if (!files['ticks.jsonl']) continue;
      drives.push(await driveFromFolder(files, dir, dir.split('/').pop()));
    }
    for (const d of drives) {
      const inFolder = d.path.includes('/') && !/\.zip$/i.test(d.path);
      const dir = inFolder ? d.path : d.path.includes('/') ? d.path.slice(0, d.path.lastIndexOf('/')) : '';
      const entries = notesByDir.get(dir);
      if (entries) attachNote(d, await readNotes(entries, async (f) => f), inFolder ? FOLDER_NOTE : noteNameFor(d.fileName));
    }
    return drives;
  }

  // ---- Review notes ----

  const NOTE_SUFFIX = '.review.json';
  const FOLDER_NOTE = 'review.json';
  const isNote = (name) => name.endsWith(NOTE_SUFFIX) || name === FOLDER_NOTE;
  const noteNameFor = (zipName) => zipName.replace(/\.zip$/i, '') + NOTE_SUFFIX;

  // Reads every note in one folder: [{ name, note }]. A note that can't be read is skipped.
  async function readNotes(entries, toFile) {
    const out = [];
    for (const [name, h] of entries) {
      try {
        const note = JSON.parse(await (await toFile(h)).text());
        if (note && typeof note === 'object') out.push({ name, note });
      } catch (_) { /* not a note */ }
    }
    return out;
  }

  // A drive's note is the one named for its file, or else one naming the same recording (a renamed ZIP).
  function attachNote(d, notes, expectedName) {
    const hit = notes.find((n) => n.name === expectedName) || notes.find((n) => n.note.drive === d.runName && n.name !== FOLDER_NOTE);
    if (hit) { d.review = hit.note; Object.defineProperty(d.review, '__file', { value: hit.name, enumerable: false }); }
  }

  /**
   * Saves a drive's review note beside its file. Asks the browser for permission to edit the
   * folder first; must be called straight from a click. Throws when the note can't be written.
   */
  async function saveReview(d, note) {
    if (!d.place) throw new Error('This drive was not opened from the Drive Library folder, so its review can\'t be saved here.');
    const ok = (await d.place.root.queryPermission({ mode: 'readwrite' })) === 'granted' ||
      (await d.place.root.requestPermission({ mode: 'readwrite' })) === 'granted';
    if (!ok) throw new Error('The browser was not allowed to save in the Drive Library folder.');
    const fh = await d.place.dir.getFileHandle(d.place.noteName, { create: true });
    const w = await fh.createWritable();
    await w.write(JSON.stringify(note, null, 2) + '\n');
    await w.close();
    d.review = note;
  }

  // The shared rules write ZIPs uncompressed in a browser (browsers only compress asynchronously).
  // This compresses each entry, so the viewer's exports are as small as the phone's.
  async function compressZip(bytes) {
    const blob = new Blob([bytes]);
    const entries = await readZipIndex(blob);
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const parts = [], central = [];
    let offset = 0;
    const u16 = (v) => [v & 255, (v >>> 8) & 255];
    const u32 = (v) => [v & 255, (v >>> 8) & 255, (v >>> 16) & 255, (v >>> 24) & 255];
    for (const [name, e] of entries) {
      const data = await readZipEntry(blob, e);
      const deflated = new Uint8Array(await new Response(new Blob([data]).stream().pipeThrough(new CompressionStream('deflate-raw'))).arrayBuffer());
      const useDeflate = deflated.length < data.length;
      const body = useDeflate ? deflated : data;
      const crc = view.getUint32(e.offset + 14, true);
      const nameBytes = new TextEncoder().encode(name);
      const common = [...u16(20), ...u16(0x0800), ...u16(useDeflate ? 8 : 0), ...u16(0), ...u16(0x21),
        ...u32(crc), ...u32(body.length), ...u32(data.length), ...u16(nameBytes.length), ...u16(0)];
      const local = new Uint8Array([...u32(0x04034b50), ...common]);
      parts.push(local, nameBytes, body);
      central.push(new Uint8Array([...u32(0x02014b50), ...u16(20), ...common, ...u16(0), ...u16(0), ...u16(0), ...u32(0), ...u32(offset)]), nameBytes);
      offset += local.length + nameBytes.length + body.length;
    }
    const cdSize = central.reduce((n, p) => n + p.length, 0);
    const end = new Uint8Array([...u32(0x06054b50), ...u16(0), ...u16(0), ...u16(entries.size), ...u16(entries.size), ...u32(cdSize), ...u32(offset), ...u16(0)]);
    return new Blob([...parts, ...central, end], { type: 'application/zip' });
  }

  return { fromDirectoryHandle, fromFiles, readZipIndex, readZipEntry, compressZip, saveReview };
})();
