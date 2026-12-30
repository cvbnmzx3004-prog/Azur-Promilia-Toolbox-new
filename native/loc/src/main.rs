use std::collections::{BTreeMap, BTreeSet};
use std::env;
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use memchr::memmem;
use aes::cipher::{BlockDecrypt, BlockEncrypt, KeyInit, generic_array::GenericArray};
use aes::{Aes128, Aes256};

mod common;
mod localize;
mod lz4hc;
mod opencc;
mod patch;

const TOOL_NAME: &str = "AzurPromilia Text Finder Native";
const TOOL_VERSION: &str = "1.5.0";
/// 单个解压结果的上限。损坏的头部可能给出几 GB 的长度，直接分配会让整个进程中止。
const MAX_UNPACKED: usize = 512 * 1024 * 1024;
/// JSON 里最多列出多少条问题（计数不受此限）
const MAX_ISSUES: usize = 500;
const UNITYFS_KEY: [u8; 16] = [
    0x7a,0x34,0x6c,0x32,0x33,0x62,0x68,0x35,0x23,0x33,0x35,0x68,0x26,0x33,0x32,0x31,
];
const UNITYFS_SIG: &[u8] = b"#$manjuuunity*!@";
const MMAP_AES_KEY: [u8; 32] = [
    0xc6,0x22,0x79,0x4f,0x63,0x86,0x0f,0x3c,0x6e,0x18,0x13,0x2e,0x2f,0x08,0x89,0x2a,
    0xff,0x23,0x5a,0xe8,0x91,0x10,0x59,0x5c,0x1f,0x1e,0x30,0x92,0xc8,0x1c,0xf2,0x97,
];
const MMAP_AES_IV: [u8; 16] = [
    0x97,0x74,0x56,0x2a,0x18,0x98,0xc9,0xf7,0x1b,0x4a,0x3a,0x0a,0xf2,0x9e,0xdf,0xeb,
];
const MMAP_PREFIX: &[u8] = &[1,0,0,0,0x10,0x10,0,0];
const UNITYFS_MAGIC: &[u8] = b"UnityFS\0";
const STATIC_MARKER: &[u8] = b"ast_staticTextKeyConfig";
const RL_PREFIX: &[u8] = b"Assets/ResourcesLang/";
const ASSETS_PREFIX: &[u8] = b"Assets/";

#[derive(Clone, Debug)]
struct Issue { error: bool, rel: String, segment: Option<usize>, message: String }
impl Issue {
    fn error(rel: &str, segment: Option<usize>, message: impl Into<String>) -> Issue { Issue { error: true, rel: rel.to_string(), segment, message: message.into() } }
    fn warn(rel: &str, segment: Option<usize>, message: impl Into<String>) -> Issue { Issue { error: false, rel: rel.to_string(), segment, message: message.into() } }
}

/// FNV-1a 64：只用来判断内容有没有变化，不是安全哈希。
const FNV_SEED: u64 = 0xcbf29ce484222325;
fn fnv1a(mut h: u64, data: &[u8]) -> u64 {
    for &b in data { h ^= b as u64; h = h.wrapping_mul(0x100000001b3); }
    h
}
fn hash_file(path: &Path) -> std::io::Result<u64> {
    let mut f = File::open(path)?;
    let mut buf = vec![0u8; 1 << 16];
    let mut h = FNV_SEED;
    loop { let n = f.read(&mut buf)?; if n == 0 { return Ok(h); } h = fnv1a(h, &buf[..n]); }
}

fn align_up(n: usize, a: usize) -> usize { (n + a - 1) & !(a - 1) }

fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 8);
    for c in s.chars() {
        match c {
            '\\' => out.push_str("\\\\"),
            '"' => out.push_str("\\\""),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}
fn js(s: &str) -> String { format!("\"{}\"", json_escape(s)) }
fn jss(s: &str) -> String { js(&s.replace('\\', "/")) }

fn truncate_chars(s: &str, n: usize) -> String {
    if s.chars().count() <= n { s.to_string() } else { s.chars().take(n).collect::<String>() + "…" }
}
fn count_cjk(s: &str) -> usize { s.chars().filter(|c| ('\u{3400}'..='\u{9fff}').contains(c)).count() }

fn aes256_cbc_decrypt(key: &[u8; 32], iv: &[u8; 16], data: &[u8]) -> Result<Vec<u8>, String> {
    if data.len() % 16 != 0 || data.is_empty() { return Err("cbc data not aligned".into()); }
    let cipher = Aes256::new(GenericArray::from_slice(key));
    let mut prev = *iv;
    let mut out = Vec::with_capacity(data.len());
    for chunk in data.chunks_exact(16) {
        let mut block = GenericArray::clone_from_slice(chunk);
        cipher.decrypt_block(&mut block);
        for i in 0..16 { out.push(block[i] ^ prev[i]); }
        prev.copy_from_slice(chunk);
    }
    let pad = *out.last().ok_or("empty cbc")? as usize;
    if pad == 0 || pad > 16 || out.len() < pad { return Err("bad pkcs7 padding".into()); }
    for &b in &out[out.len()-pad..] { if b as usize != pad { return Err("bad pkcs7 padding bytes".into()); } }
    out.truncate(out.len() - pad);
    Ok(out)
}

fn aes128_ecb_encrypt_block(cipher: &Aes128, block: &mut [u8; 16]) {
    let mut b = GenericArray::clone_from_slice(block);
    cipher.encrypt_block(&mut b);
    block.copy_from_slice(&b);
}

struct MmapKey { k: [u8; 4096] }
fn load_mmap_key(file: &mut File) -> Result<MmapKey, String> {
    file.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
    let mut header = [0u8; 4120];
    file.read_exact(&mut header).map_err(|e| format!("read mmap header: {e}"))?;
    if &header[..8] != MMAP_PREFIX { return Err("not mmap header".into()); }
    let plain = aes256_cbc_decrypt(&MMAP_AES_KEY, &MMAP_AES_IV, &header[8..])?;
    if plain.len() != 4096 { return Err(format!("mmap keystream length {}", plain.len())); }
    let mut k = [0u8; 4096]; k.copy_from_slice(&plain);
    Ok(MmapKey { k })
}

/// 读取文件绝对位置 abs_pos 起的 len 字节，并按 mmap 规则解密。
fn read_mmap_dec(file: &mut File, key: &MmapKey, abs_pos: u64, len: usize) -> Result<Vec<u8>, String> {
    file.seek(SeekFrom::Start(abs_pos)).map_err(|e| e.to_string())?;
    let mut buf = vec![0u8; len];
    file.read_exact(&mut buf).map_err(|e| format!("read at {abs_pos}: {e}"))?;
    for i in 0..len {
        let p = abs_pos + i as u64;
        let idx = ((p + key.k[((p >> 12) & 255) as usize] as u64) & 4095) as usize;
        buf[i] ^= key.k[idx];
    }
    Ok(buf)
}
struct CnCrypto { index: [u8; 16], sub: [u8; 16] }
impl CnCrypto {
    fn parse(env: &[u8]) -> Result<CnCrypto, String> {
        if env.len() < 70 { return Err("crypto envelope too short".into()); }
        let mut data = [0u8;16]; data.copy_from_slice(&env[4..20]);
        let mut key = [0u8;16]; key.copy_from_slice(&env[20..36]);
        let mut data_sig = [0u8;16]; data_sig.copy_from_slice(&env[37..53]);
        let mut key_sig = [0u8;16]; key_sig.copy_from_slice(&env[53..69]);
        let cipher = Aes128::new(GenericArray::from_slice(&UNITYFS_KEY));
        let mut ks_enc = key_sig; aes128_ecb_encrypt_block(&cipher, &mut ks_enc);
        let mut sig = [0u8;16];
        for i in 0..16 { sig[i] = ks_enc[i] ^ data_sig[i]; }
        if sig != UNITYFS_SIG { return Err("UnityCN signature mismatch".into()); }
        let mut enc = key; aes128_ecb_encrypt_block(&cipher, &mut enc);
        let mut d = [0u8;16];
        for i in 0..16 { d[i] = enc[i] ^ data[i]; }
        let mut nib = [0u8;32];
        for i in 0..16 { nib[i*2] = (d[i] >> 4) & 0xF; nib[i*2+1] = d[i] & 0xF; }
        let mut index = [0u8;16]; index.copy_from_slice(&nib[..16]);
        let mut sub = [0u8;16];
        for j in 0..4 { for i in 0..4 { sub[j*4+i] = nib[16 + i*4 + j]; } }
        Ok(CnCrypto { index, sub })
    }
    fn mix(&self, idx: usize) -> usize {
        let s = &self.sub;
        (s[((idx >> 2) & 3) + 4] as usize) + (s[idx & 3] as usize) + (s[((idx >> 4) & 3) + 8] as usize) + (s[((idx % 256) >> 6) + 12] as usize)
    }
    fn dec_byte(&self, out: &mut [u8], o: usize, idx: usize) -> Result<u8, String> {
        if o >= out.len() { return Err(format!("CN decrypt overrun off={o} len={}", out.len())); }
        let b = self.mix(idx) as i32;
        let v = out[o] as i32;
        let hi = ((self.index[(v >> 4) as usize] as i32 - b) & 0xF) << 4;
        let lo = (self.index[(v & 0xF) as usize] as i32 - b) & 0xF;
        let nv = (hi | lo) as u8;
        out[o] = nv; Ok(nv)
    }
    fn decrypt_block(&self, data: &[u8], block_index: usize) -> Result<Vec<u8>, String> {
        let mut out = data.to_vec();
        let n = out.len(); let mut off = 0usize; let mut tok_idx = block_index;
        while off < n {
            let mut idx = tok_idx;
            let cur = self.dec_byte(&mut out, off, idx)?; off += 1; idx += 1;
            let mut high = (cur >> 4) as usize; let low = (cur & 0xF) as usize;
            if high == 15 {
                let mut x = 0xFFu8;
                while x == 0xFF { x = self.dec_byte(&mut out, off, idx)?; off += 1; idx += 1; high += x as usize; }
            }
            off += high;
            if off < n {
                self.dec_byte(&mut out, off, idx)?; off += 1; idx += 1;
                self.dec_byte(&mut out, off, idx)?; off += 1; idx += 1;
                if low == 15 {
                    let mut x = 0xFFu8;
                    while x == 0xFF { x = self.dec_byte(&mut out, off, idx)?; off += 1; idx += 1; }
                }
            }
            tok_idx += 1;
        }
        Ok(out)
    }
}

// ---------------- VStringPool / LRGB 探测 ----------------

#[derive(Clone, Debug)]
struct PoolProbe {
    hash_size: u32, total: u32, start: u32, offset_start: u32, string_start: u32, count: u32, base: u32,
    sample_key1: Option<String>,
}
fn probe_pool(path: &Path, size: u64) -> Result<Option<PoolProbe>, String> {
    if size < 4140 { return Ok(None); }
    let mut file = File::open(path).map_err(|e| e.to_string())?;
    let key = load_mmap_key(&mut file)?;
    let hs_raw = read_mmap_dec(&mut file, &key, 4120, 4)?;
    let hash_size = u32::from_le_bytes(hs_raw[..4].try_into().unwrap());
    if hash_size < 20 || (hash_size as u64) + 4140 > size { return Ok(None); }
    let meta = read_mmap_dec(&mut file, &key, 4120 + hash_size as u64, 20)?;
    let total = u32::from_le_bytes(meta[0..4].try_into().unwrap());
    let start = u32::from_le_bytes(meta[4..8].try_into().unwrap());
    let offset_start = u32::from_le_bytes(meta[8..12].try_into().unwrap());
    let string_start = u32::from_le_bytes(meta[12..16].try_into().unwrap());
    let count = u32::from_le_bytes(meta[16..20].try_into().unwrap());
    if start < hash_size { return Ok(None); }
    let base = start - hash_size;
    if base != 4120 { return Ok(None); }
    if hash_size as u64 + total as u64 != size - 4120 { return Ok(None); }
    if offset_start != start.saturating_add(20) { return Ok(None); }
    if count == 0 || count > 50_000_000 { return Ok(None); }
    if string_start as u64 != (offset_start as u64).saturating_add(count as u64 * 4) { return Ok(None); }
    if (string_start as u64) < 4120 || (string_start as u64) - 4120 + 4 > size { return Ok(None); }
    let mut sample = None;
    if count > 1 {
        if let Ok(off_raw) = read_mmap_dec(&mut file, &key, (offset_start as u64) + 4, 4) {
            let off = u32::from_le_bytes(off_raw[..4].try_into().unwrap()) as u64;
            if off >= string_start as u64 && off + 4 <= size {
                if let Ok(len_raw) = read_mmap_dec(&mut file, &key, off, 4) {
                    let n = i32::from_le_bytes(len_raw[..4].try_into().unwrap());
                    if n >= 0 && n < 2000 && off + 4 + n as u64 <= size {
                        if let Ok(st) = read_mmap_dec(&mut file, &key, off + 4, n as usize) {
                            sample = Some(String::from_utf8_lossy(&st).to_string());
                        }
                    }
                }
            }
        }
    }
    Ok(Some(PoolProbe { hash_size, total, start, offset_start, string_start, count, base, sample_key1: sample }))
}

struct ByteCur<'a> { d: &'a [u8], p: usize }
impl<'a> ByteCur<'a> {
    fn u32(&mut self) -> Result<u32, String> {
        if self.p + 4 > self.d.len() { return Err("truncated".into()); }
        let v = u32::from_le_bytes(self.d[self.p..self.p+4].try_into().unwrap()); self.p += 4; Ok(v)
    }
    fn name(&mut self) -> Result<String, String> {
        let n = self.u32()? as usize;
        if n == 0 || n > 512 || self.p + n > self.d.len() { return Err("bad name".into()); }
        let s = String::from_utf8(self.d[self.p..self.p+n].to_vec()).map_err(|_| "bad utf8 name".to_string())?;
        self.p += n; Ok(s)
    }
    fn tables(&mut self) -> Result<Vec<(String,u32)>, String> {
        let n = self.u32()? as usize;
        if n > 20000 { return Err("too many tables".into()); }
        let mut out = Vec::with_capacity(n);
        for _ in 0..n {
            let nm = self.name()?; let raw = self.u32()?;
            if raw < 4120 { return Err("table offset < 4120".into()); }
            out.push((nm, raw - 4120));
        }
        Ok(out)
    }
}

#[derive(Clone, Debug, Default)]
struct LangProbe {
    shared_tables: usize,
    languages: BTreeMap<String, LangLangInfo>,
}
#[derive(Clone, Debug, Default)]
struct LangLangInfo { tables: usize, rows: u64, parsed_tables: usize }

fn parse_lang_index_body(body: &[u8]) -> Result<(Vec<(String,u32)>, BTreeMap<String, Vec<(String,u32)>>), String> {
    let mut c = ByteCur { d: body, p: 0 };
    let shared = c.tables()?;
    if shared.len() < 10 { return Err("too few shared tables".into()); }
    let nlang = c.u32()? as usize;
    if nlang == 0 || nlang > 16 { return Err("invalid language count".into()); }
    let mut langs = BTreeMap::new();
    for _ in 0..nlang {
        let nm = c.name()?; let t = c.tables()?; langs.insert(nm, t);
    }
    Ok((shared, langs))
}

fn probe_lang(path: &Path, size: u64) -> Result<Option<LangProbe>, String> {
    if size <= 4120 { return Ok(None); }
    let mut file = File::open(path).map_err(|e| e.to_string())?;
    let key = load_mmap_key(&mut file)?;
    let body_len = (size - 4120) as usize;
    let mut parsed = None;
    for chunk in [64*1024usize, 256*1024, 1024*1024, 4*1024*1024] {
        let n = chunk.min(body_len);
        if let Ok(buf) = read_mmap_dec(&mut file, &key, 4120, n) {
            if let Ok((shared, langs)) = parse_lang_index_body(&buf) { parsed = Some((shared, langs)); break; }
        }
        if n == body_len { break; }
    }
    let (shared, langs) = match parsed { Some(x) => x, None => return Ok(None) };
    let first_off = shared.iter().map(|x| x.1).min().ok_or("no shared tables")?;
    // 验证第一张表签名
    let hdr = read_mmap_dec(&mut file, &key, 4120 + first_off as u64, 24)?;
    if &hdr[4..12] != b"LRGB1001" { return Ok(None); }
    let mut out = LangProbe { shared_tables: shared.len(), languages: BTreeMap::new() };
    for (ln, tables) in langs {
        let mut info = LangLangInfo { tables: tables.len(), rows: 0, parsed_tables: 0 };
        for (_tn, off) in &tables {
            let abs = 4120u64 + *off as u64;
            if abs + 20 > size { continue; }
            if let Ok(h) = read_mmap_dec(&mut file, &key, abs, 20) {
                if &h[4..12] == b"LRGB1001" {
                    let cols = u32::from_be_bytes(h[12..16].try_into().unwrap());
                    let recs = u32::from_be_bytes(h[16..20].try_into().unwrap());
                    if cols == 2 && recs >= 3 { info.rows += (recs - 3) as u64; info.parsed_tables += 1; }
                }
            }
        }
        out.languages.insert(ln, info);
    }
    if out.languages.is_empty() { return Ok(None); }
    Ok(Some(out))
}

// ---------------- UnityFS 解析 ----------------

#[derive(Clone, Debug)]
struct UHeader { format: u32, cs: u32, us: u32, flags: u32, header_end: usize }
fn read_cstr(buf: &[u8], p: usize) -> Result<(String, usize), String> {
    let e = buf[p..].iter().position(|&b| b == 0).ok_or("unterminated string")? + p;
    let s = String::from_utf8_lossy(&buf[p..e]).to_string(); Ok((s, e + 1))
}
fn parse_ufs_header(buf: &[u8]) -> Result<Option<UHeader>, String> {
    if buf.len() < 32 || &buf[..8] != UNITYFS_MAGIC { return Ok(None); }
    let mut p = 8usize;
    let format = u32::from_be_bytes(buf[p..p+4].try_into().unwrap()); p += 4;
    let (_engine, p1) = read_cstr(buf, p)?; p = p1;
    let (_revision, p2) = read_cstr(buf, p)?; p = p2;
    if p + 20 > buf.len() { return Err("truncated UnityFS header".into()); }
    let _size = i64::from_be_bytes(buf[p..p+8].try_into().unwrap()); p += 8;
    let cs = u32::from_be_bytes(buf[p..p+4].try_into().unwrap());
    let us = u32::from_be_bytes(buf[p+4..p+8].try_into().unwrap());
    let flags = u32::from_be_bytes(buf[p+8..p+12].try_into().unwrap());
    p += 12;
    Ok(Some(UHeader { format, cs, us, flags, header_end: p }))
}
/// 返回解析出的段，以及提前停止时的原因（None = 整个文件都走完了）。
fn walk_segments(data: &[u8], rel: &str) -> (Vec<(usize, usize, UHeader)>, Option<Issue>) {
    let mut out = Vec::new(); let mut p = 0usize; let n = data.len();
    while p < n {
        let rest = &data[p..];
        if !rest.starts_with(UNITYFS_MAGIC) {
            if p == 0 {
                if rest.starts_with(MMAP_PREFIX) { return (out, None); }
                return (out, Some(Issue::warn(rel, None, "不是 UnityFS 文件，已跳过")));
            }
            if rest.iter().all(|&b| b == 0) { return (out, None); }
            let parsed = out.len();
            return (out, Some(Issue::warn(rel, Some(parsed), format!("偏移 {p} 之后有 {} 字节无法识别，已跳过", n - p))));
        }
        let idx = out.len();
        let bad = |m: &str| Some(Issue::error(rel, Some(idx), format!("{m}（偏移 {p}），之后的内容未扫描")));
        let h = match parse_ufs_header(rest) { Ok(Some(h)) => h, _ => { let e = bad("段头损坏"); return (out, e); } };
        let mut q = p + 8 + 4;
        for _ in 0..2 {
            q = match read_cstr(data, q) { Ok((_, q1)) => q1, Err(_) => { let e = bad("段头损坏"); return (out, e); } };
        }
        if q + 8 > n { let e = bad("段头被截断"); return (out, e); }
        let sz = i64::from_be_bytes(data[q..q+8].try_into().unwrap());
        if sz < 32 || sz as u64 > (n - p) as u64 { let e = bad("段长度异常或文件被截断"); return (out, e); }
        out.push((p, sz as usize, h)); p += sz as usize;
    }
    (out, None)
}

fn decompress_unity(data: &[u8], usize_: usize, comp: u32) -> Result<Vec<u8>, String> {
    if usize_ > MAX_UNPACKED { return Err(format!("解压长度异常: {usize_}")); }
    match comp & 0x3F {
        0 => { if data.len() < usize_ { return Err("raw block too short".into()); } Ok(data[..usize_].to_vec()) },
        2 | 3 => lz4_flex::block::decompress(data, usize_).map_err(|e| format!("lz4: {e}")),
        1 => Err("LZMA block unsupported on-device".into()),
        x => Err(format!("unsupported compression {x}")),
    }
}

fn parse_ufs_segment_once(buf: &[u8], force_plain: bool, ignore_padding: bool) -> Result<(Vec<u8>, UHeader), String> {
    let h = parse_ufs_header(buf)?.ok_or("not UnityFS")?;
    let seg_size = buf.len(); let flags = h.flags; let mut p = h.header_end;
    let mut crypto: Option<CnCrypto> = None;
    if (flags & 0x400) != 0 && !force_plain {
        if p + 70 > buf.len() { return Err("crypto envelope truncated".into()); }
        crypto = Some(CnCrypto::parse(&buf[p..p+70]).map_err(|e| format!("crypto parse: {e}"))?); p += 70;
    }
    if h.format >= 7 { p = align_up(p, 16); }
    let mut data_pos = p;
    let bi_comp: Vec<u8>;
    if (flags & 0x80) != 0 {
        let bs = seg_size.checked_sub(h.cs as usize).ok_or("blocksInfoAtEnd range")?;
        bi_comp = buf[bs..bs + h.cs as usize].to_vec();
    } else {
        if p + h.cs as usize > buf.len() { return Err("blocksInfo range".into()); }
        bi_comp = buf[p..p + h.cs as usize].to_vec(); data_pos = p + h.cs as usize;
    }
    let info = decompress_unity(&bi_comp, h.us as usize, flags)?;
    if info.len() < 20 { return Err("blocksInfo too short".into()); }
    let nblocks = i32::from_be_bytes(info[16..20].try_into().unwrap());
    if nblocks < 0 || 20 + 10 * nblocks as usize > info.len() { return Err("invalid block count".into()); }
    let mut dp = data_pos;
    if (flags & 0x200) != 0 && !ignore_padding { dp = align_up(dp, 16); }
    let mut plain = Vec::new();
    for i in 0..nblocks as usize {
        let base = 20 + 10 * i;
        let u = u32::from_be_bytes(info[base..base+4].try_into().unwrap()) as usize;
        let c = u32::from_be_bytes(info[base+4..base+8].try_into().unwrap()) as usize;
        let f = u16::from_be_bytes(info[base+8..base+10].try_into().unwrap()) as u32;
        if dp + c > buf.len() { return Err("block data out of range".into()); }
        let mut raw = buf[dp..dp+c].to_vec(); dp += c;
        if (f & 0x100) != 0 && (f & 0x3F) != 0 && crypto.is_some() { raw = crypto.as_ref().unwrap().decrypt_block(&raw, i).map_err(|e| format!("{e} block={i} comp={} f={:#x}", f & 0x3F, f))?; }
        let dec = decompress_unity(&raw, u, f & 0x3F)?;
        plain.extend_from_slice(&dec);
    }
    Ok((plain, h))
}
fn parse_ufs_segment(buf: &[u8]) -> Result<(Vec<u8>, UHeader), String> {
    let h = parse_ufs_header(buf)?.ok_or("not UnityFS")?;
    let flags = h.flags;
    let mut variants = vec![(false, false)];
    if flags & 0x400 != 0 { variants.push((true, false)); }
    if flags & 0x200 != 0 { if flags & 0x400 != 0 { variants.push((false, true)); variants.push((true, true)); } else { variants.push((false, true)); } }
    let mut last = String::from("UnityFS parse failed");
    for (fp, ip) in variants { match parse_ufs_segment_once(buf, fp, ip) { Ok(x) => return Ok(x), Err(e) => { if std::env::var("AZP_DEBUG").is_ok() { eprintln!("DBG variant plain={fp} pad={ip}: {e}"); } last = e; } } }
    Err(last)
}

// ---------------- Static UI / ResourcesLang ----------------
struct StaticParsed { object_offset: usize, language: String, entries: usize, cjk_entries: usize, content_hash: u64, samples: Vec<(String,String)> }
fn find_all(hay: &[u8], needle: &[u8]) -> Vec<usize> {
    if needle.is_empty() { return Vec::new(); }
    memmem::find_iter(hay, needle).collect()
}
fn parse_static_ui(plain: &[u8], markers: &[usize]) -> (Vec<StaticParsed>, Vec<String>) {
    let mut out = Vec::new();
    let mut failures = Vec::new();
    for &pos in markers {
        if pos < 32 { continue; }
        let marker_len = i32::from_le_bytes(plain[pos-4..pos].try_into().unwrap());
        if marker_len != STATIC_MARKER.len() as i32 { continue; }
        let name_off = pos - 4;
        let name_end = name_off + 4 + align_up(STATIC_MARKER.len(), 4);
        let mut cur = name_end;
        let parsed = (|| -> Result<StaticParsed, String> {
            if cur + 4 > plain.len() { return Err("eof".into()); }
            let ll = i32::from_le_bytes(plain[cur..cur+4].try_into().unwrap()); cur += 4;
            if ll <= 0 || ll > 64 || cur + ll as usize > plain.len() { return Err("lang".into()); }
            let language = String::from_utf8_lossy(&plain[cur..cur+ll as usize]).to_string();
            cur = align_up(cur + ll as usize, 4);
            if cur + 4 > plain.len() { return Err("eof".into()); }
            let cnt = i32::from_le_bytes(plain[cur..cur+4].try_into().unwrap()); cur += 4;
            if cnt <= 0 || cnt > 100000 { return Err("count".into()); }
            let mut entries = 0usize; let mut cjk_entries = 0usize; let mut samples = Vec::new();
            let mut content_hash = FNV_SEED;
            for _ in 0..cnt {
                if cur + 4 > plain.len() { return Err("eof".into()); }
                let kl = i32::from_le_bytes(plain[cur..cur+4].try_into().unwrap()); cur += 4;
                if kl < 0 || kl > 4096 || cur + kl as usize > plain.len() { return Err("keylen".into()); }
                let key = String::from_utf8_lossy(&plain[cur..cur+kl as usize]).to_string(); cur = align_up(cur + kl as usize, 4);
                if cur + 4 > plain.len() { return Err("eof".into()); }
                let vl = i32::from_le_bytes(plain[cur..cur+4].try_into().unwrap()); cur += 4;
                if vl < 0 || vl > 4_000_000 || cur + vl as usize > plain.len() { return Err("vallen".into()); }
                let val = String::from_utf8_lossy(&plain[cur..cur+vl as usize]);
                cur = align_up(cur + vl as usize, 4);
                content_hash = fnv1a(fnv1a(content_hash, &(key.len() as u64).to_le_bytes()), key.as_bytes());
                content_hash = fnv1a(fnv1a(content_hash, &(val.len() as u64).to_le_bytes()), val.as_bytes());
                entries += 1;
                if count_cjk(&val) > 0 { cjk_entries += 1; }
                if samples.len() < 5 && !val.is_empty() { samples.push((key, truncate_chars(&val, 120))); }
            }
            Ok(StaticParsed { object_offset: name_off, language, entries, cjk_entries, content_hash, samples })
        })();
        match parsed {
            Ok(x) => out.push(x),
            Err(e) => failures.push(format!("静态 UI 解析失败（偏移 {name_off}，原因 {e}）")),
        }
    }
    (out, failures)
}
fn is_path_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || matches!(b, b'_' | b'@' | b'.' | b'+' | b'/' | b'-')
}
fn extract_paths_after_prefix(plain: &[u8], prefix: &[u8], require_contains: Option<&[u8]>) -> Vec<String> {
    let mut out: BTreeSet<String> = BTreeSet::new();
    for pos in find_all(plain, prefix) {
        let mut e = pos + prefix.len();
        while e < plain.len() && is_path_byte(plain[e]) && e - pos < 280 { e += 1; }
        if e <= pos + prefix.len() { continue; }
        let s = String::from_utf8_lossy(&plain[pos..e]).to_string();
        if let Some(req) = require_contains { if !s.as_bytes().windows(req.len()).any(|w| w == req) { continue; } }
        out.insert(s);
    }
    out.into_iter().collect()
}

#[derive(Clone, Debug)]
struct StaticUiFinding {
    bundle: String, rel: String, segment: usize, offset: usize, segment_size: usize, object_offset: usize,
    language: String, entries: usize, cjk_entries: usize, content_hash: u64, container_paths: Vec<String>, samples: Vec<(String,String)>,
}
#[derive(Clone, Debug)]
struct ResourceLangAsset { bundle: String, rel: String, asset_path: String, lang_from_path: String }

fn scan_bundle(path: &Path, rel: &str) -> (Vec<StaticUiFinding>, Vec<String>, usize, Vec<Issue>) {
    let data = match fs::read(path) { Ok(d) => d, Err(e) => return (Vec::new(), Vec::new(), 0, vec![Issue::error(rel, None, format!("读取失败: {e}"))]) };
    let (segs, stop) = walk_segments(&data, rel);
    let mut findings = Vec::new(); let mut rl_paths: BTreeSet<String> = BTreeSet::new();
    let mut issues: Vec<Issue> = stop.into_iter().collect();
    for (si, (off, sz, h)) in segs.iter().enumerate() {
        let (plain, _h2) = match parse_ufs_segment(&data[*off..*off+*sz]) {
            Ok(x) => x,
            Err(e) => { issues.push(Issue::error(rel, Some(si), format!("解包失败 flags={:#x} fmt={} len={sz}: {e}", h.flags, h.format))); continue; }
        };
        for p in extract_paths_after_prefix(&plain, RL_PREFIX, None) { rl_paths.insert(p); }
        let markers = find_all(&plain, STATIC_MARKER);
        if markers.is_empty() { continue; }
        let (parsed, failures) = parse_static_ui(&plain, &markers);
        if parsed.is_empty() {
            // 同名的其它对象本来就解析不出来，所以只在整段一个都没解析出时报告
            for f in failures.into_iter().take(3) { issues.push(Issue::warn(rel, Some(si), f)); }
            continue;
        }
        let mut cpaths = Vec::new();
        for p in extract_paths_after_prefix(&plain, ASSETS_PREFIX, Some(b"ast_staticTextKeyConfig")) {
            if !cpaths.contains(&p) { cpaths.push(p); }
            if cpaths.len() >= 3 { break; }
        }
        for p in parsed {
            findings.push(StaticUiFinding {
                bundle: path.file_name().unwrap_or_default().to_string_lossy().to_string(),
                rel: rel.to_string(), segment: si, offset: *off, segment_size: *sz,
                object_offset: p.object_offset, language: p.language, entries: p.entries, cjk_entries: p.cjk_entries,
                content_hash: p.content_hash, container_paths: cpaths.clone(), samples: p.samples,
            });
        }
    }
    (findings, rl_paths.into_iter().collect(), segs.len(), issues)
}

#[derive(Clone, Debug)]
struct MmapFinding {
    kind: String, name: String, path: String, size: u64, mtime: u64,
    pool: Option<PoolProbe>, lang: Option<LangProbe>, content_hash: u64,
}
fn scan_mmap_files(res_root: &Path) -> (Vec<MmapFinding>, Vec<String>, Vec<Issue>) {
    let mut files: Vec<(PathBuf, String)> = Vec::new(); let mut notes = Vec::new(); let mut issues = Vec::new();
    let rd = match fs::read_dir(res_root) { Ok(x) => x, Err(e) => return (Vec::new(), vec![format!("资源根目录读取失败: {e}")], issues) };
    let mut raw_dirs = 0usize;
    for ent in rd.flatten() {
        let p = ent.path(); let name = p.file_name().unwrap_or_default().to_string_lossy().to_string();
        if !(name.starts_with("raw_") && name.ends_with("_package")) { continue; }
        raw_dirs += 1;
        let bf = p.join("BundleFiles");
        let list = match fs::read_dir(&bf) { Ok(x) => x, Err(e) => { issues.push(Issue::warn(&format!("{name}/BundleFiles"), None, format!("目录读取失败: {e}"))); continue } };
        for f in list.flatten() {
            let fp = f.path();
            if fp.extension().map(|x| x.to_string_lossy().to_lowercase()) != Some("r".into()) { continue; }
            let rel = format!("{name}/BundleFiles/{}", fp.file_name().unwrap_or_default().to_string_lossy());
            let mut head = [0u8; 8];
            match File::open(&fp).and_then(|mut f| f.read_exact(&mut head)) {
                Ok(_) => {},
                Err(e) => { issues.push(Issue::warn(&rel, None, format!("读不到文件头: {e}"))); continue }
            }
            if &head == MMAP_PREFIX { files.push((fp, rel)); }
        }
    }
    if raw_dirs == 0 { notes.push("没有找到 raw_*_package 目录，语言表和字符串池未扫描（游戏可能调整了目录结构）".to_string()); }
    else if files.is_empty() { notes.push("raw_*_package 里没有 MMap 表文件".to_string()); }
    files.sort();
    let total = files.len();
    let mut out = Vec::new();
    let mut unknown = 0usize;
    for (n, (fp, rel)) in files.into_iter().enumerate() {
        if n % 10 == 0 || n + 1 == total { println!("PROGRESS_TABLE {}/{total}", n + 1); }
        let meta = match fs::metadata(&fp) { Ok(x) => x, Err(e) => { issues.push(Issue::error(&rel, None, format!("读取属性失败: {e}"))); continue } };
        let size = meta.len();
        let mtime = meta.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
        let name = fp.file_name().unwrap_or_default().to_string_lossy().to_string();
        let mut rec = MmapFinding { kind: "other_mmap".into(), name, path: fp.to_string_lossy().to_string(), size, mtime, pool: None, lang: None, content_hash: 0 };
        let mut pool_error: Option<String> = None;
        match probe_pool(&fp, size) {
            Ok(Some(p)) => { rec.kind = "vstring_pool".into(); rec.pool = Some(p); },
            Ok(None) => {},
            Err(e) => { pool_error = Some(format!("字符串池探测失败: {e}")); },
        }
        if rec.kind == "other_mmap" {
            match probe_lang(&fp, size) {
                Ok(Some(l)) => {
                    rec.kind = "language_table".into();
                    for (ln, info) in &l.languages {
                        if info.parsed_tables < info.tables { issues.push(Issue::warn(&rel, None, format!("语言 {ln} 只解析出 {}/{} 张表", info.parsed_tables, info.tables))); }
                    }
                    rec.lang = Some(l);
                },
                Ok(None) => {
                    match pool_error { Some(e) => issues.push(Issue::error(&rel, None, e)), None => unknown += 1 }
                },
                Err(e) => { issues.push(Issue::error(&rel, None, format!("语言表探测失败: {e}"))); },
            }
        }
        if rec.kind != "other_mmap" {
            match hash_file(&fp) { Ok(h) => rec.content_hash = h, Err(e) => issues.push(Issue::warn(&rel, None, format!("计算指纹失败: {e}"))) }
        }
        out.push(rec);
    }
    if unknown > 0 { notes.push(format!("另有 {unknown} 个 MMap 表不是语言表或字符串池")); }
    (out, notes, issues)
}

#[derive(Clone, Debug)]
struct ScanSummary {
    default_bundles: usize, default_segments: usize, default_errors: usize,
    static_ui: Vec<StaticUiFinding>, resourceslang_assets: Vec<ResourceLangAsset>, notes: Vec<String>, issues: Vec<Issue>, elapsed_ms: u128,
}
fn scan_default_package(res_root: &Path, threads: usize, skip_default: bool) -> ScanSummary {
    let mut notes = Vec::new();
    if skip_default {
        notes.push("skipped default_package scan".into());
        return ScanSummary { default_bundles: 0, default_segments: 0, default_errors: 0, static_ui: Vec::new(), resourceslang_assets: Vec::new(), notes, issues: Vec::new(), elapsed_ms: 0 };
    }
    let bf = res_root.join("default_package").join("BundleFiles");
    let mut bundles: Vec<PathBuf> = match fs::read_dir(&bf) {
        Ok(rd) => rd.flatten().map(|e| e.path()).filter(|p| p.is_file() && p.extension().map(|x| x.to_string_lossy().to_lowercase()) == Some("r".into())).collect(),
        Err(e) => { notes.push(format!("default_package/BundleFiles read failed: {e}")); Vec::new() }
    };
    bundles.sort();
    let total = bundles.len();
    if total == 0 && notes.is_empty() { notes.push("default_package/BundleFiles 里没有 .r 文件".to_string()); }
    let step = (total / 100).clamp(1, 50);
    let queue = Arc::new(Mutex::new(bundles.into_iter().enumerate()));
    let static_all = Arc::new(Mutex::new(Vec::<StaticUiFinding>::new()));
    let rl_all = Arc::new(Mutex::new(BTreeSet::<(String,String,String)>::new()));
    let errors = Arc::new(AtomicUsize::new(0));
    let issues_all = Arc::new(Mutex::new(Vec::<Issue>::new()));
    let segs = Arc::new(AtomicUsize::new(0));
    let done = Arc::new(AtomicUsize::new(0));
    let t0 = Instant::now();
    let worker_count = threads.max(1).min(8);
    std::thread::scope(|scope| {
        for _ in 0..worker_count {
            let queue = Arc::clone(&queue); let static_all = Arc::clone(&static_all); let rl_all = Arc::clone(&rl_all);
            let errors = Arc::clone(&errors); let segs = Arc::clone(&segs); let done = Arc::clone(&done);
            let issues_all = Arc::clone(&issues_all);
            scope.spawn(move || loop {
                let item = { queue.lock().unwrap().next() };
                let (idx, path) = match item { Some(x) => x, None => break };
                let name = path.file_name().unwrap_or_default().to_string_lossy().to_string();
                let rel = format!("default_package/BundleFiles/{name}");
                let (fnd, rls, nseg, found_issues) = scan_bundle(&path, &rel);
                let nerr = found_issues.iter().filter(|i| i.error).count();
                if !found_issues.is_empty() { issues_all.lock().unwrap().extend(found_issues); }
                if !fnd.is_empty() { static_all.lock().unwrap().extend(fnd); }
                if !rls.is_empty() {
                    let mut g = rl_all.lock().unwrap();
                    for p in rls { g.insert((name.clone(), rel.clone(), p)); }
                }
                errors.fetch_add(nerr, Ordering::Relaxed); segs.fetch_add(nseg, Ordering::Relaxed);
                let d = done.fetch_add(1, Ordering::Relaxed) + 1;
                if d % step == 0 || d == total {
                    let speed = d as f64 / t0.elapsed().as_secs_f64().max(0.001);
                    println!("PROGRESS {d}/{total} err={} {:.1}/s", errors.load(Ordering::Relaxed), speed);
                }
                let _ = idx;
            });
        }
    });
    let mut static_ui = static_all.lock().unwrap().clone();
    static_ui.sort_by(|a,b| b.entries.cmp(&a.entries).then(a.bundle.cmp(&b.bundle)).then(a.segment.cmp(&b.segment)).then(a.object_offset.cmp(&b.object_offset)));
    let mut issues = issues_all.lock().unwrap().clone();
    issues.sort_by(|a,b| a.rel.cmp(&b.rel).then(a.segment.cmp(&b.segment)));
    let mut resourceslang_assets = Vec::new();
    for (bundle, rel, asset_path) in rl_all.lock().unwrap().iter() {
        let parts: Vec<&str> = asset_path.split('/').collect();
        let lang_from_path = if parts.len() > 2 && parts[0] == "Assets" && parts[1] == "ResourcesLang" { parts[2].to_string() } else { String::new() };
        resourceslang_assets.push(ResourceLangAsset { bundle: bundle.clone(), rel: rel.clone(), asset_path: asset_path.clone(), lang_from_path });
    }
    ScanSummary { default_bundles: total, default_segments: segs.load(Ordering::Relaxed), default_errors: errors.load(Ordering::Relaxed), static_ui, resourceslang_assets, notes, issues, elapsed_ms: t0.elapsed().as_millis() }
}

fn write_json(res_root: &Path, mmap: &[MmapFinding], summary: &ScanSummary, skip_default: bool) -> String {
    let mut o = String::new();
    let unix = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    o.push_str("{\n  \"schema\": 2,\n");
    o.push_str(&format!("  \"tool\": {{\"name\": {}, \"version\": {}}},\n", js(TOOL_NAME), js(TOOL_VERSION)));
    o.push_str(&format!("  \"generated_at_unix\": {},\n", unix));
    o.push_str(&format!("  \"res_root\": {},\n", jss(&res_root.to_string_lossy())));
    o.push_str(&format!("  \"skip_default_scan\": {},\n", if skip_default { "true" } else { "false" }));
    o.push_str(&format!("  \"elapsed_ms\": {},\n", summary.elapsed_ms));
    let pools: Vec<&MmapFinding> = mmap.iter().filter(|m| m.kind == "vstring_pool").collect();
    let langs: Vec<&MmapFinding> = mmap.iter().filter(|m| m.kind == "language_table").collect();
    o.push_str("  \"string_pools\": [\n");
    for (i, m) in pools.iter().enumerate() {
        if let Some(p) = &m.pool {
            o.push_str(&format!("    {{\"name\": {}, \"path\": {}, \"size\": {}, \"mtime\": {}, \"hash_size\": {}, \"total\": {}, \"start\": {}, \"offset_start\": {}, \"string_start\": {}, \"count\": {}, \"base\": {}, \"sample_key1\": {}, \"content_hash\": \"{:016x}\"}}{}\n",
                js(&m.name), jss(&m.path), m.size, m.mtime, p.hash_size, p.total, p.start, p.offset_start, p.string_start, p.count, p.base, match &p.sample_key1 { Some(s) => js(s), None => "null".into() }, m.content_hash, if i + 1 < pools.len() { "," } else { "" }));
        }
    }
    o.push_str("  ],\n  \"language_tables\": [\n");
    for (i, m) in langs.iter().enumerate() {
        if let Some(l) = &m.lang {
            let mut lm = String::new();
            for (j, (ln, info)) in l.languages.iter().enumerate() {
                lm.push_str(&format!("{}: {{\"tables\": {}, \"parsed_tables\": {}, \"rows\": {}}}", js(ln), info.tables, info.parsed_tables, info.rows));
                if j + 1 < l.languages.len() { lm.push_str(", "); }
            }
            o.push_str(&format!("    {{\"name\": {}, \"path\": {}, \"size\": {}, \"mtime\": {}, \"shared_tables\": {}, \"languages\": {{{}}}, \"content_hash\": \"{:016x}\"}}{}\n",
                js(&m.name), jss(&m.path), m.size, m.mtime, l.shared_tables, lm, m.content_hash, if i + 1 < langs.len() { "," } else { "" }));
        }
    }
    o.push_str("  ],\n  \"static_ui\": [\n");
    for (i, s) in summary.static_ui.iter().enumerate() {
        let cps: Vec<String> = s.container_paths.iter().map(|x| js(x)).collect();
        let mut samples = String::new();
        for (j, (k, v)) in s.samples.iter().enumerate() { samples.push_str(&format!("{{\"key\": {}, \"value\": {}}}", js(k), js(v))); if j + 1 < s.samples.len() { samples.push_str(", "); } }
        o.push_str(&format!("    {{\"bundle\": {}, \"rel\": {}, \"segment\": {}, \"offset\": {}, \"segment_size\": {}, \"object_offset\": {}, \"language\": {}, \"entries\": {}, \"cjk_entries\": {}, \"content_hash\": \"{:016x}\", \"container_paths\": [{}], \"samples\": [{}]}}{}\n",
            js(&s.bundle), js(&s.rel), s.segment, s.offset, s.segment_size, s.object_offset, js(&s.language), s.entries, s.cjk_entries, s.content_hash, cps.join(", "), samples, if i + 1 < summary.static_ui.len() { "," } else { "" }));
    }
    o.push_str("  ],\n  \"resourceslang_assets\": [\n");
    for (i, a) in summary.resourceslang_assets.iter().enumerate() {
        o.push_str(&format!("    {{\"bundle\": {}, \"rel\": {}, \"asset_path\": {}, \"lang_from_path\": {}}}{}\n", js(&a.bundle), js(&a.rel), js(&a.asset_path), js(&a.lang_from_path), if i + 1 < summary.resourceslang_assets.len() { "," } else { "" }));
    }
    o.push_str("  ],\n");
    o.push_str(&format!("  \"scan\": {{\"default_bundles\": {}, \"default_segments\": {}, \"default_errors\": {}}},\n", summary.default_bundles, summary.default_segments, summary.default_errors));
    let errors = summary.issues.iter().filter(|i| i.error).count();
    o.push_str(&format!("  \"issue_counts\": {{\"error\": {}, \"warning\": {}}},\n", errors, summary.issues.len() - errors));
    // 错误排在前面，超过上限时先丢警告
    let mut listed: Vec<&Issue> = summary.issues.iter().collect();
    listed.sort_by_key(|i| !i.error);
    listed.truncate(MAX_ISSUES);
    let items: Vec<String> = listed.iter().map(|i| format!("    {{\"level\": {}, \"rel\": {}, \"segment\": {}, \"message\": {}}}",
        js(if i.error { "error" } else { "warning" }), js(&i.rel), i.segment.map(|x| x.to_string()).unwrap_or_else(|| "null".into()), js(&i.message))).collect();
    o.push_str(&format!("  \"issues\": [\n{}\n  ],\n", items.join(",\n")));
    o.push_str(&format!("  \"notes\": [{}]\n", summary.notes.iter().map(|n| js(n)).collect::<Vec<_>>().join(", ")));
    o.push_str("}\n"); o
}

fn print_help() {
    println!("{} {}", TOOL_NAME, TOOL_VERSION);
    println!("Usage:");
    println!("  azp_scan scan <res_root> <out_json> [--skip-default] [--threads N]");
    println!("  azp_scan patch <res_root> <payload_dir> <backup_dir> <out_json>");
    println!("  azp_scan restore <res_root> <payload_dir> <backup_dir> <out_json>");
    println!("  azp_scan version");
}

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 2 { print_help(); return; }
    match args[1].as_str() {
        "version" | "--version" => { println!("{} {}", TOOL_NAME, TOOL_VERSION); return; }
        "help" | "--help" | "-h" => { print_help(); return; }
        "localize" | "unlocalize" | "status" | "learn" => { std::process::exit(localize::cli(&args)); }
        "patch" => { std::process::exit(patch::cli_patch(&args)); }
        "restore" => { std::process::exit(patch::cli_restore(&args)); }
        "scan" => {},
        other => { eprintln!("unknown command: {other}"); print_help(); std::process::exit(2); }
    }
    if args.len() < 4 { print_help(); std::process::exit(2); }
    let res_root = PathBuf::from(&args[2]);
    let out_json = PathBuf::from(&args[3]);
    let mut skip_default = false; let mut threads = 4usize;
    let mut i = 4usize;
    while i < args.len() {
        match args[i].as_str() {
            "--skip-default" => { skip_default = true; i += 1; }
            "--threads" => { if i + 1 < args.len() { threads = args[i+1].parse().unwrap_or(4); } i += 2; }
            _ => { i += 1; }
        }
    }
    let total_t0 = Instant::now();
    println!("TEXTFINDER_START {}", jss(&res_root.to_string_lossy()));
    let (mmap, mmap_notes, mmap_issues) = scan_mmap_files(&res_root);
    for m in &mmap {
        match m.kind.as_str() {
            "vstring_pool" => { let p = m.pool.as_ref().unwrap(); println!("POOL {} size={} count={} sample1={:?}", m.name, m.size, p.count, p.sample_key1); },
            "language_table" => { let l = m.lang.as_ref().unwrap(); let s: Vec<String> = l.languages.iter().map(|(k,v)| format!("{}:{}表/{}行", k, v.tables, v.rows)).collect(); println!("LANG {} size={} {}", m.name, m.size, s.join(", ")); },
            _ => {},
        }
    }
    let mut summary = scan_default_package(&res_root, threads, skip_default);
    summary.notes.splice(0..0, mmap_notes);
    summary.issues.extend(mmap_issues);
    println!("STATIC_UI_COUNT {} RESLANG_COUNT {}", summary.static_ui.len(), summary.resourceslang_assets.len());
    let json = write_json(&res_root, &mmap, &summary, skip_default);
    if let Some(parent) = out_json.parent() { let _ = fs::create_dir_all(parent); }
    match fs::write(&out_json, &json) {
        Ok(_) => println!("OUTPUT_JSON {}", jss(&out_json.to_string_lossy())),
        Err(e) => { eprintln!("write output json failed: {e}"); std::process::exit(3); }
    }
    println!("RESULT_JSON_BEGIN");
    print!("{}", json);
    if !json.ends_with('\n') { println!(); }
    println!("RESULT_JSON_END");
    println!("TEXTFINDER_DONE elapsed_ms={} errors={}", total_t0.elapsed().as_millis(), summary.issues.iter().filter(|i| i.error).count());
}
