//! 汉化工具与星原探测器共用：预设格式、字符串池、语言表、游戏文件定位。
//! 两个项目各带一份同样的文件，改格式时请一起改。
#![allow(dead_code)]
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::path::Path;

use sha2::{Digest, Sha256};

use super::*;

// ---------------- mmap body XOR (symmetric) ----------------
pub(crate) fn mmap_xor_inplace(data: &mut [u8]) -> Result<(), String> {
    if data.len() < 4120 || &data[..8] != MMAP_PREFIX { return Err("not mmap header".into()); }
    let plain = aes256_cbc_decrypt(&MMAP_AES_KEY, &MMAP_AES_IV, &data[8..4120])?;
    if plain.len() != 4096 { return Err("bad mmap keystream length".into()); }
    let mut k = [0u8; 4096]; k.copy_from_slice(&plain);
    const PERIOD: usize = 1 << 20;
    let mut period = vec![0u8; PERIOD];
    for b in 0..256usize {
        let sh = k[b] as usize;
        let off = b * 4096;
        period[off..off + (4096 - sh)].copy_from_slice(&k[sh..]);
        period[off + (4096 - sh)..off + 4096].copy_from_slice(&k[..sh]);
    }
    let body = &mut data[4120..];
    for (i, b) in body.iter_mut().enumerate() {
        let p = 4120usize + i;
        *b ^= period[p & (PERIOD - 1)];
    }
    Ok(())
}

pub(crate) const UI_MARK: &[u8] = b"ast_staticTextKeyConfig";

pub fn sha256_hex(d: &[u8]) -> String {
    Sha256::digest(d).iter().map(|b| format!("{:02x}", b)).collect()
}
pub(crate) fn crc32(d: &[u8]) -> u32 { let mut h = crc32fast::Hasher::new(); h.update(d); h.finalize() }
pub(crate) fn text_hash(s: &str) -> u64 { fnv1a(FNV_SEED, s.as_bytes()) }
pub(crate) fn le32(b: &[u8], p: usize) -> Result<u32, String> {
    b.get(p..p + 4).map(|x| u32::from_le_bytes(x.try_into().unwrap())).ok_or_else(|| "数据越界".to_string())
}
pub(crate) fn esc(s: &str) -> String { s.replace('\\', "\\\\").replace('\t', "\\t").replace('\n', "\\n").replace('\r', "\\r") }
pub(crate) fn unesc(s: &str) -> String {
    let mut o = String::with_capacity(s.len()); let mut it = s.chars();
    while let Some(c) = it.next() {
        if c != '\\' { o.push(c); continue; }
        match it.next() { Some('t') => o.push('\t'), Some('n') => o.push('\n'), Some('r') => o.push('\r'), Some(x) => o.push(x), None => o.push('\\') }
    }
    o
}

// ---------------------------------------------------------------- 预设

/// 预设文件（UTF-8，制表符分隔）：
/// `T 表名` 之后的 `R 行号 国服译文`：国服官方译文，按剧情表行号对齐，台服日服通用
/// `U key 译文`：静态界面；`P 原文指纹 译文`：按原文匹配（内置日服译文）
#[derive(Default)]
pub struct Preset { pub rows: BTreeMap<String, BTreeMap<i64, String>>, pub pool: HashMap<u64, String>, pub ui: HashMap<String, String>, pub info: BTreeMap<String, String> }
impl Preset {
    pub fn load(path: &Path) -> Result<Preset, String> {
        let s = fs::read_to_string(path).map_err(|e| format!("读取预设 {} 失败: {e}", path.display()))?;
        let mut lines = s.lines();
        if lines.next() != Some("AZPPRESET1") { return Err("不是预设文件（缺少 AZPPRESET1 头）".into()); }
        let mut p = Preset::default();
        let mut table = String::new();
        for l in lines {
            let mut f = l.splitn(3, '\t');
            match (f.next(), f.next(), f.next()) {
                (Some("P"), Some(h), Some(v)) => { p.pool.insert(u64::from_str_radix(h, 16).map_err(|_| "预设指纹损坏")?, unesc(v)); }
                (Some("U"), Some(k), Some(v)) => { p.ui.insert(unesc(k), unesc(v)); }
                (Some("T"), Some(t), None) => table = t.to_string(),
                (Some("R"), Some(id), Some(v)) => { p.rows.entry(table.clone()).or_default().insert(id.parse().map_err(|_| "预设行号损坏")?, unesc(v)); }
                (Some("I"), Some(k), Some(v)) => { p.info.insert(k.into(), v.into()); }
                _ => {}
            }
        }
        Ok(p)
    }
    /// 叠加另一份预设，后者覆盖前者
    pub fn merge(&mut self, n: Preset) {
        for (t, rows) in n.rows { self.rows.entry(t).or_default().extend(rows); }
        self.pool.extend(n.pool); self.ui.extend(n.ui); self.info.extend(n.info);
    }
    pub fn row_count(&self) -> usize { self.rows.values().map(|r| r.len()).sum() }
    pub fn save(&self, path: &Path) -> Result<(), String> {
        let mut o = String::from("AZPPRESET1\n");
        for (k, v) in &self.info { o.push_str(&format!("I\t{k}\t{v}\n")); }
        for (t, rows) in &self.rows {
            o.push_str(&format!("T\t{t}\n"));
            for (id, v) in rows { o.push_str(&format!("R\t{id}\t{}\n", esc(v))); }
        }
        let mut keys: Vec<_> = self.pool.keys().collect(); keys.sort();
        for k in keys { o.push_str(&format!("P\t{k:016x}\t{}\n", esc(&self.pool[k]))); }
        let mut uk: Vec<_> = self.ui.keys().collect(); uk.sort();
        for k in uk { o.push_str(&format!("U\t{}\t{}\n", esc(k), esc(&self.ui[k]))); }
        if let Some(d) = path.parent() { let _ = fs::create_dir_all(d); }
        fs::write(path, o).map_err(|e| format!("写预设失败: {e}"))
    }
}

/// 占位符、富文本标签必须一致，否则游戏里可能显示错乱
pub(crate) fn tokens(s: &str) -> Vec<String> {
    let c: Vec<char> = s.chars().collect();
    let mut out = Vec::new(); let mut i = 0;
    while i < c.len() {
        let close = match c[i] { '{' => Some('}'), '<' => Some('>'), _ => None };
        if let Some(e) = close {
            if let Some(n) = c[i + 1..].iter().take(60).position(|&x| x == e) {
                let inner = &c[i + 1..i + 1 + n];
                // <中文书名号用法> 不算标签
                if c[i] == '{' || inner.first().map_or(false, |x| x.is_ascii_alphabetic() || *x == '/' || *x == '#') {
                    out.push(c[i..i + n + 2].iter().collect()); i += n + 2; continue;
                }
            }
        }
        if c[i] == '%' && i + 1 < c.len() && "sdf".contains(c[i + 1]) { out.push(format!("%{}", c[i + 1])); i += 2; continue; }
        i += 1;
    }
    out.sort(); out
}
pub(crate) fn digits(s: &str) -> Vec<String> {
    let mut v = Vec::new(); let mut cur = String::new();
    for c in s.chars() {
        let d = match c { '0'..='9' => Some(c), '０'..='９' => char::from_u32(c as u32 - '０' as u32 + '0' as u32), _ => None };
        match d { Some(d) => cur.push(d), None => if !cur.is_empty() { v.push(std::mem::take(&mut cur)); } }
    }
    if !cur.is_empty() { v.push(cur); }
    v.sort(); v
}
pub(crate) fn safe_pair(src: &str, dst: &str) -> bool {
    if tokens(src) != tokens(dst) { return false; }
    let (a, b) = (digits(src), digits(dst));
    a.is_empty() || b.is_empty() || a == b
}

// ---------------------------------------------------------------- 字符串池 / 语言表

pub(crate) struct Pool { pub raw: Vec<u8>, pub plain: Vec<u8>, pub off_start: usize, pub count: usize }
impl Pool {
    pub(crate) fn open(path: &Path) -> Result<Pool, String> { Pool::from_raw(fs::read(path).map_err(|e| format!("读取 {} 失败: {e}", path.display()))?) }
    pub(crate) fn from_raw(raw: Vec<u8>) -> Result<Pool, String> {
        let mut plain = raw.clone(); mmap_xor_inplace(&mut plain)?;
        let hs = le32(&plain, 4120)? as usize;
        let m = 4120 + hs;
        let off_start = le32(&plain, m + 8)? as usize;
        let count = le32(&plain, m + 16)? as usize;
        if count == 0 || off_start.checked_add(count.saturating_mul(4)).map_or(true, |e| e > plain.len()) { return Err("字符串池索引越界".into()); }
        Ok(Pool { raw, plain, off_start, count })
    }
    pub(crate) fn offset(&self, k: usize) -> usize { u32::from_le_bytes(self.plain[self.off_start + k * 4..self.off_start + k * 4 + 4].try_into().unwrap()) as usize }
    /// (文件偏移, 字节长度)
    pub(crate) fn slot(&self, k: usize) -> Option<(usize, usize)> {
        if k >= self.count { return None; }
        let off = self.offset(k);
        if off < 4120 { return None; }
        let n = le32(&self.plain, off).ok()? as i32;
        if n < 0 || off + 4 + n as usize > self.plain.len() { return None; }
        Some((off, n as usize))
    }
    pub(crate) fn text(&self, k: usize) -> Option<&str> {
        let (off, n) = self.slot(k)?;
        std::str::from_utf8(&self.plain[off + 4..off + 4 + n]).ok()
    }
}

/// 语言 → 表名 → 行 (id, key)
pub(crate) type Lang = BTreeMap<String, BTreeMap<String, Vec<(i64, u32)>>>;

pub(crate) fn open_lang(path: &Path) -> Result<Lang, String> {
    let mut raw = fs::read(path).map_err(|e| format!("读取语言表失败: {e}"))?;
    mmap_xor_inplace(&mut raw)?;
    let body = &raw[4120..];
    let (_, langs) = parse_lang_index_body(body)?;
    let mut out = Lang::new();
    for (ln, tables) in langs {
        let mut tm = BTreeMap::new();
        for (name, off) in tables {
            // parse_lang_index_body 返回的偏移相对于解密后的 body
            let s = off as usize + 4;
            let h = body.get(s..s + 32).ok_or("语言表头越界")?;
            if &h[..8] != b"LRGB1001" { return Err(format!("语言表 {ln}/{name} 签名不对")); }
            let be = |i: usize| u32::from_be_bytes(h[8 + i * 4..12 + i * 4].try_into().unwrap()) as usize;
            let (cols, recs) = (be(0), be(1));
            if cols != 2 || recs < 3 { continue; }
            let mut p = s + 36 - 4 + 4 + be(2) + be(3) + be(4) + be(5);
            let isz = le32(body, p + 4)? as usize;
            p += 8 + isz;
            let mut rows = Vec::with_capacity(recs - 3);
            for _ in 0..recs - 3 {
                let r = body.get(p..p + 12).ok_or("语言表行越界")?;
                rows.push((i64::from_le_bytes(r[..8].try_into().unwrap()), u32::from_le_bytes(r[8..].try_into().unwrap())));
                p += 12;
            }
            tm.insert(name, rows);
        }
        out.insert(ln, tm);
    }
    Ok(out)
}

pub(crate) fn keys_of(lang: &Lang, name: &str) -> HashSet<u32> {
    lang.get(name).map(|t| t.values().flatten().map(|r| r.1).collect()).unwrap_or_default()
}

// ---------------------------------------------------------------- 定位游戏文件

pub(crate) struct Located { pub pool: String, pub lang: String, pub ui: Option<(String, usize, usize)> }

/// 文件名每个版本都变，所以按内容识别
pub(crate) fn locate(res: &Path, want: &str, need_ui: bool) -> Result<Located, String> {
    let (mmap, _, _) = scan_mmap_files(res);
    let rel = |p: &str| Path::new(p).strip_prefix(res).map(|x| x.to_string_lossy().to_string()).map_err(|_| "路径异常".to_string());
    let pool = mmap.iter().filter(|m| m.kind == "vstring_pool").max_by_key(|m| m.pool.as_ref().map_or(0, |p| p.count))
        .ok_or("找不到字符串池（游戏资源没下载完，或目录结构变了）")?;
    let lang = mmap.iter().filter(|m| m.kind == "language_table" && m.lang.as_ref().map_or(false, |l| l.languages.contains_key(want)))
        .max_by_key(|m| m.size).ok_or_else(|| format!("找不到包含 {want} 的语言表"))?;
    let ui = if need_ui {
        let threads = std::thread::available_parallelism().map_or(4, |n| n.get()).min(8);
        let s = scan_default_package(res, threads, false);
        s.static_ui.iter().filter(|u| u.language == want).max_by_key(|u| u.entries).map(|u| (u.rel.clone(), u.offset, u.segment_size))
    } else { None };
    Ok(Located { pool: rel(&pool.path)?, lang: rel(&lang.path)?, ui })
}

/// 解出 (语言, [(key, value)], 数据起点, 数据终点)
pub(crate) fn parse_ui(plain: &[u8], want: &str) -> Option<(String, Vec<(String, String)>, usize, usize)> {
    let align4 = |n: usize| (n + 3) & !3;
    let read = |p: &mut usize| -> Option<String> {
        let n = u32::from_le_bytes(plain.get(*p..*p + 4)?.try_into().ok()?) as usize;
        if n > 1 << 20 { return None; }
        let s = std::str::from_utf8(plain.get(*p + 4..*p + 4 + n)?).ok()?.to_string();
        *p += 4 + align4(n); Some(s)
    };
    'next: for pos in find_all(plain, UI_MARK) {
        if pos < 4 || le32(plain, pos - 4).ok()? as usize != UI_MARK.len() { continue; }
        let mut p = pos + align4(UI_MARK.len());
        let lang = match read(&mut p) { Some(x) if x == want => x, _ => continue };
        let cnt = le32(plain, p).ok()? as usize; p += 4;
        if cnt == 0 || cnt > 100000 { continue; }
        let start = p;
        let mut pairs = Vec::with_capacity(cnt);
        for _ in 0..cnt {
            match (read(&mut p), read(&mut p)) { (Some(k), Some(v)) => pairs.push((k, v)), _ => continue 'next }
        }
        return Some((lang, pairs, start, p.min(plain.len())));
    }
    None
}

