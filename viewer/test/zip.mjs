// A stored (uncompressed) ZIP, enough for the test.
export function zip(files) {
  const table = Array.from({ length: 256 }, (_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? (c >>> 1) ^ 0xedb88320 : c >>> 1; return c >>> 0; });
  const crc = (b) => { let c = -1; for (const x of b) c = table[(c ^ x) & 255] ^ (c >>> 8); return (c ^ -1) >>> 0; };
  const parts = [], central = []; let off = 0;
  const u16 = (v) => Buffer.from([v & 255, v >> 8 & 255]);
  const u32 = (v) => { const b = Buffer.alloc(4); b.writeUInt32LE(v >>> 0); return b; };
  for (const [name, text] of Object.entries(files)) {
    const data = Buffer.from(text), n = Buffer.from(name);
    const head = Buffer.concat([u16(20), u16(0), u16(0), u16(0), u16(0x21), u32(crc(data)), u32(data.length), u32(data.length), u16(n.length), u16(0)]);
    const local = Buffer.concat([u32(0x04034b50), head, n, data]);
    central.push(Buffer.concat([u32(0x02014b50), u16(20), head, u16(0), u16(0), u16(0), u32(0), u32(off), n]));
    parts.push(local); off += local.length;
  }
  const cd = Buffer.concat(central);
  return Buffer.concat([...parts, cd, u32(0x06054b50), u16(0), u16(0), u16(central.length), u16(central.length), u32(cd.length), u32(off), u16(0)]);
}

