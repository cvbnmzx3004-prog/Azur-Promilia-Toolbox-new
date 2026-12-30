//! 版本无关的汉化引擎：按“原文内容”匹配译文，而不是按固定文件位置。
//! 游戏更新后，旧译文自动沿用到新文件；只有新增/改过的原文需要更新预设。
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::Write as _;
use std::path::{Path, PathBuf};


use super::lz4hc;
use super::opencc::Converter;
use super::common::*;
use super::*;

/// 手工译文：每行 `原文<TAB>译文`（和“未汉化清单”同一格式，填上第三列即可）
fn load_custom(path: &Path) -> Result<HashMap<String, String>, String> {
    let s = fs::read_to_string(path).map_err(|e| format!("读取手工译文失败: {e}"))?;
    let mut m = HashMap::new();
    for l in s.lines() {
        let f: Vec<&str> = l.trim_start_matches('\u{feff}').split('\t').collect();
        let (src, dst) = match f.len() { 2 => (f[0], f[1]), 3 => (f[1], f[2]), _ => continue };
        if !dst.is_empty() && src != "原文" { m.insert(unesc(src), unesc(dst)); }
    }
    Ok(m)
}

// ---------------------------------------------------------------- 规划与写入字符串池

struct PoolStats { kept: usize, translated: usize, rows: usize, total_rows: usize, moved: usize, untranslated: Vec<(&'static str, String, usize)> }

struct Slot { off: usize, cap: usize, key: u32, new: Option<Vec<u8>>, alt: Option<Vec<u8>>, pinned: bool }

/// 池里除索引表外，是否还有别处直接记录了这些字符串的位置（哈希段、其他索引等）；有则不移动
fn referenced_elsewhere(pool: &Pool, offs: &[usize]) -> HashSet<usize> {
    let mut bits = vec![0u64; pool.plain.len() / 64 + 1];
    for &o in offs { bits[o / 64] |= 1 << (o % 64); }
    let (ts, te) = (pool.off_start, pool.off_start + pool.count * 4);
    let mut hit = HashSet::new();
    let mut i = 4120;
    while i + 4 <= pool.plain.len() {
        if i + 4 > ts && i < te { i = te; continue; }
        let v = u32::from_le_bytes([pool.plain[i], pool.plain[i + 1], pool.plain[i + 2], pool.plain[i + 3]]) as usize;
        if v < pool.plain.len() && bits[v / 64] >> (v % 64) & 1 == 1 { hit.insert(v); }
        i += 1;
    }
    hit
}

/// 写入前的最后一道检查：改动只落在允许范围内，其他字符串（含配音、配乐、音效名称）一个字节都没变
fn verify_untouched(pool: &Pool, out: &[u8], slots: &[Slot]) -> Result<usize, String> {
    let mut ranges: Vec<(usize, usize)> = slots.iter().map(|s| (s.off, s.off + 4 + s.cap)).collect();
    let mine: HashSet<u32> = slots.iter().map(|s| s.key).collect();
    ranges.extend(slots.iter().map(|s| { let o = pool.off_start + s.key as usize * 4; (o, o + 4) }));
    ranges.sort();
    let mut r = 0;
    for (i, (a, b)) in pool.plain.iter().zip(out).enumerate() {
        if a == b { continue; }
        while r < ranges.len() && ranges[r].1 <= i { r += 1; }
        if r >= ranges.len() || i < ranges[r].0 { return Err(format!("安全检查未通过：位置 {i} 不应被改动，已放弃写入")); }
    }
    let mut kept = 0;
    for k in 0..pool.count {
        if mine.contains(&(k as u32)) { continue; }
        let o = pool.off_start + k * 4;
        if out[o..o + 4] != pool.plain[o..o + 4] { return Err(format!("安全检查未通过：字符串 {k} 的索引被改动")); }
        if let Some((off, n)) = pool.slot(k) {
            if out[off..off + 4 + n] != pool.plain[off..off + 4 + n] { return Err(format!("安全检查未通过：字符串 {k} 内容被改动")); }
        }
        kept += 1;
    }
    Ok(kept)
}

/// 返回补丁后的整个文件（大小与 CRC32 不变）
fn patch_pool(pool: &Pool, lang: &Lang, want: &str, compact: bool, translate: &dyn Fn(u32, &str) -> (Option<String>, Option<String>)) -> Result<(Vec<u8>, PoolStats), String> {
    let mine = keys_of(lang, want);
    let mut others = HashSet::new();
    for name in lang.keys().filter(|n| n.as_str() != want) { others.extend(keys_of(lang, name)); }
    let mut rows: HashMap<u32, usize> = HashMap::new();
    for r in lang.get(want).ok_or("语言表缺少目标语言")?.values().flatten() { *rows.entry(r.1).or_default() += 1; }
    // 被两个以上 key 指向的位置不能动
    let mut users: HashMap<usize, u32> = HashMap::with_capacity(pool.count);
    for k in 0..pool.count { *users.entry(pool.offset(k)).or_default() += 1; }

    let mut st = PoolStats { kept: 0, translated: 0, rows: 0, total_rows: 0, moved: 0, untranslated: Vec::new() };
    let mut slots: Vec<Slot> = Vec::new();
    let mut keys: Vec<u32> = mine.iter().copied().collect(); keys.sort();
    for k in keys {
        // 纯英文数字的串可能是资源名、音频事件名：不翻译也不移动
        let text = match pool.text(k as usize) { Some(t) if !t.is_ascii() => t.to_string(), _ => continue };
        let n = rows.get(&k).copied().unwrap_or(0);
        st.total_rows += n;
        let exclusive = !others.contains(&k) && users[&pool.offset(k as usize)] == 1;
        let (first, second) = translate(k, &text);
        let usable = |t: &String| safe_pair(&text, t);
        let had = first.is_some();
        let mut choices = [first, second].into_iter().flatten().filter(usable);
        let first = choices.next();
        let alt = choices.next().filter(|t| *t != text).map(String::into_bytes);
        let new = match first {
            None => { st.untranslated.push((if had { "占位符或数字不一致" } else { "无译文" }, text.clone(), n)); None }
            Some(t) if t == text => { st.rows += n; None }
            Some(_) if !exclusive => { st.untranslated.push(("与其他语言或其他键共用", text.clone(), n)); None }
            Some(t) => Some(t.into_bytes()),
        };
        if exclusive { let (off, cap) = pool.slot(k as usize).unwrap(); slots.push(Slot { off, cap, key: k, new, alt, pinned: false }); }
    }
    slots.sort_by_key(|s| s.off);
    if compact {
        let offs: Vec<usize> = slots.iter().map(|s| s.off).collect();
        let hit = referenced_elsewhere(pool, &offs);
        for s in &mut slots { s.pinned = hit.contains(&s.off); }
    }

    let mut out = pool.plain.clone();
    let mut pad: Option<usize> = None;
    // 原位写入的译文 (偏移, 原长度, 内容)，没有现成空位时从这里腾 4 字节
    let mut inplace: Vec<(usize, usize, Vec<u8>)> = Vec::new();
    let mut i = 0;
    while i < slots.len() {
        // 一段首尾相接、全部属于目标语言的字符串
        let mut j = i + 1;
        while j < slots.len() && !slots[j - 1].pinned && !slots[j].pinned && slots[j - 1].off + 4 + slots[j - 1].cap == slots[j].off { j += 1; }
        let run = &mut slots[i..j];
        i = j;
        let overflow = run.iter().any(|s| s.new.as_ref().map_or(false, |n| n.len() > s.cap));
        if overflow {
            let avail: usize = run.iter().map(|s| 4 + s.cap).sum();
            loop {
                let need: usize = run.iter().map(|s| 4 + s.new.as_ref().map_or(s.cap, |n| n.len())).sum();
                let over = |s: &Slot| s.new.as_ref().map_or(0, |n| n.len().saturating_sub(s.cap));
                if compact && run.len() > 1 && need <= avail { break; }
                // 放不下（或未开启重排）：保留超长最多的那条原文
                let worst = (0..run.len()).max_by_key(|&x| over(&run[x])).unwrap();
                if over(&run[worst]) == 0 { break; }
                // 先换成较短的备用译文（台服：直接繁简转换；日服：内置旧译文）
                if let Some(a) = run[worst].alt.take() { if a.len() <= run[worst].cap { run[worst].new = Some(a); continue; } }
                let text = pool.text(run[worst].key as usize).unwrap_or("").to_string();
                st.untranslated.push((if compact { "放不下" } else { "译文比原文长（可开启长句重排）" }, text, rows[&run[worst].key]));
                run[worst].new = None;
            }
        }
        for s in run.iter() { if s.new.is_some() { st.translated += 1; st.rows += rows[&s.key]; } }
        if run.iter().all(|s| s.new.is_none()) { continue; }

        let size: Vec<usize> = run.iter().map(|s| 4 + s.new.as_ref().map_or(s.cap, |n| n.len())).collect();
        let (start, end) = (run[0].off, run[run.len() - 1].off + 4 + run[run.len() - 1].cap);
        // 尽量不移动：先向后顺延，再从段尾向前收
        let mut at: Vec<usize> = Vec::with_capacity(run.len());
        let mut prev = start;
        for (x, s) in run.iter().enumerate() { let p = s.off.max(prev); at.push(p); prev = p + size[x]; }
        let mut limit = end;
        for x in (0..run.len()).rev() { at[x] = at[x].min(limit - size[x]); limit = at[x]; }
        if limit < start { return Err("重排计算错误".into()); }

        out[start..end].fill(0);
        let mut cursor = start;
        for (x, s) in run.iter().enumerate() {
            let body: &[u8] = match &s.new { Some(n) => n, None => &pool.plain[s.off + 4..s.off + 4 + s.cap] };
            let p = at[x];
            if pad.is_none() && p >= cursor + 4 { pad = Some(p - 4); }
            out[p..p + 4].copy_from_slice(&(body.len() as u32).to_le_bytes());
            out[p + 4..p + 4 + body.len()].copy_from_slice(body);
            cursor = p + 4 + body.len();
            if p == s.off { if let Some(n) = &s.new { inplace.push((p, s.cap, n.clone())); } }
            if p != s.off {
                let o = pool.off_start + s.key as usize * 4;
                out[o..o + 4].copy_from_slice(&(p as u32).to_le_bytes());
                st.moved += 1;
            }
        }
        if pad.is_none() && end >= cursor + 4 { pad = Some(end - 4); }
    }
    if st.translated == 0 { return Err("没有任何可写入的译文（预设与当前版本不匹配，或已经汉化过）".into()); }
    st.kept = verify_untouched(pool, &out, &slots)?;
    mmap_xor_inplace(&mut out)?;
    let target = crc32(&pool.raw);
    if crc32(&out) != target {
        let pos = match pad { Some(p) => p, None => make_room(&mut out, &inplace).ok_or("没有可用于 CRC 配平的空位")? };
        if !patch::crcfix_patch(&mut out, target, pos) { return Err("CRC32 配平失败".into()); }
    }
    Ok((out, st))
}

/// 简体与繁体字节数相同时整个池里可能没有空隙：把某一句的全角标点换成半角腾出 4 字节
fn make_room(plain_patched: &mut Vec<u8>, inplace: &[(usize, usize, Vec<u8>)]) -> Option<usize> {
    // out 此时已重新加密，需要先解开再改
    const MAP: [(char, char); 7] = [('，', ','), ('！', '!'), ('？', '?'), ('：', ':'), ('；', ';'), ('（', '('), ('）', ')')];
    for (off, cap, bytes) in inplace {
        let mut t = std::str::from_utf8(bytes).ok()?.to_string();
        while cap.checked_sub(t.len()).map_or(false, |f| f < 4) {
            match t.char_indices().find_map(|(i, c)| MAP.iter().find(|m| m.0 == c).map(|m| (i, c, m.1))) {
                Some((i, c, h)) => t.replace_range(i..i + c.len_utf8(), &h.to_string()),
                None => break,
            }
        }
        if cap.checked_sub(t.len()).map_or(true, |f| f < 4) { continue; }
        mmap_xor_inplace(plain_patched).ok()?;
        plain_patched[*off..*off + 4].copy_from_slice(&(t.len() as u32).to_le_bytes());
        plain_patched[off + 4..off + 4 + cap].fill(0);
        plain_patched[off + 4..off + 4 + t.len()].copy_from_slice(t.as_bytes());
        mmap_xor_inplace(plain_patched).ok()?;
        return Some(off + 4 + cap - 4);
    }
    None
}

// ---------------------------------------------------------------- 静态 UI

fn enc_str(o: &mut Vec<u8>, s: &str) {
    o.extend_from_slice(&(s.len() as u32).to_le_bytes()); o.extend_from_slice(s.as_bytes());
    while o.len() % 4 != 0 { o.push(0); }
}

fn encrypt_block(c: &CnCrypto, data: &[u8], index: usize) -> Result<Vec<u8>, String> {
    let mut inv = [0u8; 16];
    for i in 0..16 { inv[c.index[i] as usize] = i as u8; }
    let mut out = data.to_vec();
    let n = out.len();
    // 返回明文字节（LZ4 的结构要按明文走）
    let enc = |out: &mut Vec<u8>, off: &mut usize, idx: &mut usize| -> Result<u8, String> {
        if *off >= out.len() { return Err("加密越界".into()); }
        let b = c.mix(*idx); let v = out[*off];
        out[*off] = inv[((v >> 4) as usize + b) & 15] * 16 + inv[((v & 15) as usize + b) & 15];
        *off += 1; *idx += 1; Ok(v)
    };
    let (mut off, mut tok) = (0usize, index);
    while off < n {
        let mut idx = tok;
        let t = enc(&mut out, &mut off, &mut idx)?;
        let mut high = (t >> 4) as usize; let low = t & 15;
        if high == 15 { loop { let x = enc(&mut out, &mut off, &mut idx)?; high += x as usize; if x != 255 { break; } } }
        off += high;
        if off < n {
            enc(&mut out, &mut off, &mut idx)?; enc(&mut out, &mut off, &mut idx)?;
            if low == 15 { loop { if enc(&mut out, &mut off, &mut idx)? != 255 { break; } } }
        }
        tok += 1;
    }
    Ok(out)
}

/// 只重建目标段，段长与段 CRC32 保持不变
fn rebuild_segment(seg: &[u8], new_plain_of: &dyn Fn(&[u8]) -> Result<Vec<u8>, String>) -> Result<Vec<u8>, String> {
    let h = parse_ufs_header(seg)?.ok_or("静态 UI 段不是 UnityFS")?;
    if h.flags & 0x80 != 0 { return Err("静态 UI 段的目录在末尾，暂不支持".into()); }
    let mut p = h.header_end;
    let crypto = if h.flags & 0x400 != 0 {
        let c = CnCrypto::parse(seg.get(p..p + 70).ok_or("加密头截断")?)?; p += 70; Some(c)
    } else { None };
    let ep = p;
    if h.format >= 7 { p = align_up(p, 16); }
    let info = decompress_unity(seg.get(p..p + h.cs as usize).ok_or("目录越界")?, h.us as usize, h.flags)?;
    p += h.cs as usize;
    if h.flags & 0x200 != 0 { p = align_up(p, 16); }
    let nb = u32::from_be_bytes(info.get(16..20).ok_or("目录过短")?.try_into().unwrap()) as usize;
    if 20 + nb * 10 > info.len() { return Err("块数量异常".into()); }
    let mut blocks = Vec::new(); let mut plain = Vec::new();
    for i in 0..nb {
        let e = &info[20 + i * 10..30 + i * 10];
        let u = u32::from_be_bytes(e[0..4].try_into().unwrap()) as usize;
        let c = u32::from_be_bytes(e[4..8].try_into().unwrap()) as usize;
        let f = u16::from_be_bytes(e[8..10].try_into().unwrap());
        let raw = seg.get(p..p + c).ok_or("块越界")?.to_vec(); p += c;
        let data = match &crypto { Some(cr) if f & 0x100 != 0 && f & 0x3f != 0 => cr.decrypt_block(&raw, i)?, _ => raw.clone() };
        let dec = decompress_unity(&data, u, (f & 0x3f) as u32)?;
        blocks.push((plain.len(), dec.len(), f, raw)); plain.extend_from_slice(&dec);
    }
    let new_plain = new_plain_of(&plain)?;
    if new_plain.len() != plain.len() { return Err("静态 UI 明文长度改变".into()); }

    let mut ni = info.clone(); let mut datas = Vec::new();
    for (i, (at, len, f, raw)) in blocks.iter().enumerate() {
        let chunk = &new_plain[*at..*at + *len];
        let (data, flag) = if chunk == &plain[*at..*at + *len] { (raw.clone(), *f) } else {
            let z = lz4hc::compress(chunk);
            if z.len() < chunk.len() {
                match &crypto { Some(cr) => (encrypt_block(cr, &z, i)?, (*f & !0x3f) | 0x103), None => (z, (*f & !0x3f) | 3) }
            } else { (chunk.to_vec(), *f & !0x13f) }
        };
        ni[24 + i * 10..28 + i * 10].copy_from_slice(&(data.len() as u32).to_be_bytes());
        ni[28 + i * 10..30 + i * 10].copy_from_slice(&flag.to_be_bytes());
        datas.push(data);
    }
    let ci = if h.flags & 0x3f == 0 { ni.clone() } else { lz4hc::compress(&ni) };
    let mut out = seg[..ep].to_vec();
    // size(8) cs(4) us(4) flags(4) 紧挨着 header_end
    let he = h.header_end;
    out[he - 12..he - 8].copy_from_slice(&(ci.len() as u32).to_be_bytes());
    out[he - 8..he - 4].copy_from_slice(&(ni.len() as u32).to_be_bytes());
    if h.format >= 7 { out.resize(align_up(out.len(), 16), 0); }
    let gap = out.len() - ep;
    out.extend_from_slice(&ci);
    if h.flags & 0x200 != 0 { out.resize(align_up(out.len(), 16), 0); }
    for d in datas { out.extend_from_slice(&d); }
    if out.len() > seg.len() { return Err(format!("重建后比原段大 {} 字节", out.len() - seg.len())); }
    let free = seg.len() - out.len();
    out.resize(seg.len(), 0);
    let pos = if gap >= 4 { ep } else if free >= 4 { seg.len() - 4 } else { return Err("静态 UI 段没有 CRC 配平空位".into()); };
    if !patch::crcfix_patch(&mut out, crc32(seg), pos) { return Err("静态 UI 段 CRC32 配平失败".into()); }
    // 回读核对
    let (back, _) = parse_ufs_segment(&out)?;
    if back != new_plain { return Err("静态 UI 重建后回读不一致".into()); }
    Ok(out)
}

/// 返回 (整个包, 改写条数, 放不下条数)
fn patch_ui(raw: &[u8], off: usize, size: usize, want: &str, translate: &dyn Fn(&str, &str) -> (Option<String>, Option<String>)) -> Result<(Vec<u8>, usize, usize), String> {
    let seg = raw.get(off..off + size).ok_or("静态 UI 段越界")?;
    let stats = std::cell::Cell::new((0usize, 0usize));
    let new_seg = rebuild_segment(seg, &|plain| {
        let (_, pairs, start, end) = parse_ui(plain, want).ok_or("解析静态 UI 失败")?;
        let cands: Vec<(Option<String>, Option<String>)> = pairs.iter().map(|(k, v)| {
            if v.is_ascii() { return (None, None); }
            let (a, b) = translate(k, v);
            let ok = |t: &String| t != v && safe_pair(v, t);
            (a.filter(&ok), b.filter(&ok))
        }).collect();
        let mut new: Vec<Option<String>> = cands.iter().map(|c| c.0.clone().or_else(|| c.1.clone())).collect();
        let cost = |s: &str| 4 + ((s.len() + 3) & !3);
        let mut used: usize = pairs.iter().zip(&new).map(|((k, v), n)| cost(k) + cost(n.as_deref().unwrap_or(v))).sum();
        let mut order: Vec<usize> = (0..pairs.len()).filter(|&i| new[i].as_ref().map_or(false, |n| cost(n) > cost(&pairs[i].1))).collect();
        order.sort_by_key(|&i| cost(new[i].as_ref().unwrap()) - cost(&pairs[i].1));
        let mut dropped = 0;
        while used > end - start {
            let i = order.pop().ok_or("静态 UI 空间不足")?;
            let spare = cands[i].1.clone().filter(|t| cost(t) <= cost(&pairs[i].1) && new[i].as_ref() != Some(t));
            let after = spare.as_deref().map_or(cost(&pairs[i].1), |t| cost(t));
            used = used - cost(new[i].as_ref().unwrap()) + after;
            if spare.is_none() { dropped += 1; }
            new[i] = spare;
        }
        let mut body = Vec::with_capacity(end - start);
        let mut changed = 0;
        for ((k, v), n) in pairs.iter().zip(&new) { enc_str(&mut body, k); enc_str(&mut body, n.as_deref().unwrap_or(v)); if n.is_some() { changed += 1; } }
        stats.set((changed, dropped));
        if changed == 0 { return Ok(plain.to_vec()); }
        body.resize(end - start, 0);
        let mut out = plain.to_vec(); out[start..end].copy_from_slice(&body);
        Ok(out)
    })?;
    let mut all = raw.to_vec(); all[off..off + size].copy_from_slice(&new_seg);
    let (c, d) = stats.get();
    Ok((all, c, d))
}

// ---------------------------------------------------------------- 备份状态

/// state.txt 每行：相对路径, 原版 sha, 写过的 sha（逗号分隔）, 写入开始时间（0 = 已完成）
#[derive(Clone)]
struct Rec { rel: String, orig: String, patched: String, pending: u64 }
impl Rec {
    fn wrote(&self, sha: &str) -> bool { self.patched.split(',').any(|x| x == sha) }
    /// 写到一半被打断留下的残缺文件：长度不超过原版，且修改时间落在那次写入的时间窗内
    fn interrupted(&self, path: &Path, len: usize, orig_len: u64) -> bool {
        if self.pending == 0 || len as u64 > orig_len { return false; }
        let t = fs::metadata(path).and_then(|m| m.modified()).ok()
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map_or(0, |d| d.as_secs());
        t + 5 >= self.pending && t <= self.pending + 600
    }
}
fn now() -> u64 { std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(1, |d| d.as_secs().max(1)) }
/// 原地写（保留文件属主和权限）并落盘
fn write_sync(path: &Path, data: &[u8]) -> std::io::Result<()> {
    let mut f = fs::OpenOptions::new().write(true).create(true).open(path)?;
    f.write_all(data)?;
    f.set_len(data.len() as u64)?;
    f.sync_all()
}

fn load_state(dir: &Path) -> Vec<Rec> {
    fs::read_to_string(dir.join("state.txt")).unwrap_or_default().lines().filter_map(|l| {
        let f: Vec<&str> = l.split('\t').collect();
        if f.len() != 4 || f[0].contains("..") || f[0].starts_with('/') { return None; }
        Some(Rec { rel: f[0].into(), orig: f[1].into(), patched: f[2].into(), pending: f[3].parse().unwrap_or(0) })
    }).collect()
}
fn save_state(dir: &Path, recs: &[Rec]) -> Result<(), String> {
    let s: String = recs.iter().map(|r| format!("{}\t{}\t{}\t{}\n", r.rel, r.orig, r.patched, r.pending)).collect();
    let tmp = dir.join("state.tmp");
    let mut f = fs::File::create(&tmp).map_err(|e| format!("写状态失败: {e}"))?;
    f.write_all(s.as_bytes()).and_then(|_| f.sync_all()).map_err(|e| format!("写状态失败: {e}"))?;
    fs::rename(tmp, dir.join("state.txt")).map_err(|e| format!("写状态失败: {e}"))
}
fn backup_path(dir: &Path, orig: &str, rel: &str) -> PathBuf { dir.join(&orig[..16.min(orig.len())]).join(rel) }

/// 读出原版内容：当前文件若是我们写过的版本，就改用备份（换预设时不需要先还原）
fn read_original(res: &Path, backup: &Path, state: &[Rec], rel: &str) -> Result<(Vec<u8>, String), String> {
    let cur = fs::read(res.join(rel)).map_err(|e| format!("读取 {rel} 失败: {e}"))?;
    let sha = sha256_hex(&cur);
    let rec = state.iter().rev().find(|r| {
        if r.rel != rel || sha == r.orig { return false; }
        r.wrote(&sha) || fs::metadata(backup_path(backup, &r.orig, rel)).map_or(false, |m| r.interrupted(&res.join(rel), cur.len(), m.len()))
    });
    match rec {
        None => Ok((cur, sha)),
        Some(r) => {
            let b = fs::read(backup_path(backup, &r.orig, rel)).map_err(|_| format!("{rel} 已汉化过，但找不到原版备份"))?;
            if sha256_hex(&b) != r.orig { return Err(format!("{rel} 的备份已损坏")); }
            Ok((b, r.orig.clone()))
        }
    }
}

/// files: (相对路径, 原版内容, 新内容)。先全部备份，再写入；任一失败就全部写回原版。
fn commit(res: &Path, backup: &Path, files: &[(String, Vec<u8>, Vec<u8>)]) -> Result<(), String> {
    fs::create_dir_all(backup).map_err(|e| format!("创建备份目录失败: {e}"))?;
    let mut state = load_state(backup);
    for (rel, orig, new) in files {
        let sha = sha256_hex(orig);
        let b = backup_path(backup, &sha, rel);
        if !b.is_file() || sha256_hex(&fs::read(&b).unwrap_or_default()) != sha {
            fs::create_dir_all(b.parent().unwrap()).map_err(|e| format!("创建备份目录失败: {e}"))?;
            write_sync(&b, orig).map_err(|e| format!("写备份失败: {e}"))?;
            if sha256_hex(&fs::read(&b).map_err(|e| e.to_string())?) != sha { return Err("备份校验失败，未修改游戏文件".into()); }
        }
        // 保留上一次写入的指纹：本次中断时，盘上可能仍是上一版
        let mut patched = sha256_hex(new);
        if let Ok(cur) = fs::read(res.join(rel)) {
            let c = sha256_hex(&cur);
            if c != sha && state.iter().any(|r| r.rel == *rel && r.wrote(&c)) { patched = format!("{patched},{c}"); }
        }
        state.retain(|r| r.rel != *rel);
        state.push(Rec { rel: rel.clone(), orig: sha, patched, pending: now() });
    }
    save_state(backup, &state)?;
    let result: Result<(), String> = files.iter().try_for_each(|(rel, _, new)| {
        write_sync(&res.join(rel), new).map_err(|e| format!("写入 {rel} 失败: {e}"))?;
        if fs::read(res.join(rel)).map_err(|e| e.to_string())? != *new { return Err(format!("{rel} 写入后校验失败")); }
        Ok(())
    });
    if let Err(e) = result {
        let rolled = files.iter().fold(true, |ok, (rel, orig, _)| write_sync(&res.join(rel), orig).is_ok() && ok);
        if rolled { for r in &mut state { r.pending = 0; } let _ = save_state(backup, &state); }
        return Err(format!("{e}；{}", if rolled { "已写回原版" } else { "写回原版也失败，请点“还原”或在游戏内修复资源" }));
    }
    for r in &mut state { r.pending = 0; }
    // 游戏更新后旧文件会改名或消失，对应记录不再需要
    state.retain(|r| res.join(&r.rel).is_file());
    save_state(backup, &state)
}

pub fn restore(res: &Path, backup: &Path) -> Result<String, String> {
    let mut state = load_state(backup);
    if state.is_empty() { return Err("没有汉化记录，无需还原".into()); }
    let (mut done, mut already, mut skipped) = (0, 0, 0);
    for r in &mut state {
        let cur = match fs::read(res.join(&r.rel)) { Ok(c) => c, Err(_) => { skipped += 1; continue } };
        let sha = sha256_hex(&cur);
        if sha == r.orig { already += 1; r.pending = 0; continue; }
        // 游戏更新过的文件不覆盖
        let interrupted = fs::metadata(backup_path(backup, &r.orig, &r.rel)).map_or(false, |m| r.interrupted(&res.join(&r.rel), cur.len(), m.len()));
        if !r.wrote(&sha) && !interrupted { skipped += 1; continue; }
        let b = fs::read(backup_path(backup, &r.orig, &r.rel)).map_err(|_| format!("找不到备份: {}", r.rel))?;
        if sha256_hex(&b) != r.orig { return Err(format!("备份已损坏: {}", r.rel)); }
        write_sync(&res.join(&r.rel), &b).map_err(|e| format!("写回 {} 失败: {e}", r.rel))?;
        if sha256_hex(&fs::read(res.join(&r.rel)).map_err(|e| e.to_string())?) != r.orig { return Err(format!("写回后校验失败: {}", r.rel)); }
        r.pending = 0;
        done += 1;
    }
    save_state(backup, &state)?;
    Ok(format!("还原 {done} 个文件，{already} 个本来就是原版，{skipped} 个已被游戏更新或删除（未改动）"))
}

/// 接管 AzurTextFinder 1.x 固定补丁的备份：当前文件是它写过的版本时，把原版搬进本工具的备份目录
fn import_legacy(res: &Path, backup: &Path, legacy_root: &Path) -> Result<usize, String> {
    let dirs = match fs::read_dir(legacy_root) { Ok(d) => d, Err(_) => return Ok(0) };
    let mut state = load_state(backup);
    let mut n = 0;
    for dir in dirs.flatten().map(|e| e.path()) {
        let meta = match fs::read_to_string(dir.join("patch_meta.txt")) { Ok(m) => meta_map(&m), Err(_) => continue };
        for kind in ["pool", "ui"] {
            let (rel, orig) = match (meta.get(&format!("{kind}_rel")), meta.get(&format!("{kind}_orig_sha256"))) { (Some(a), Some(b)) => (a, b), _ => continue };
            if rel.contains("..") || rel.starts_with('/') || orig.len() != 64 { continue; }
            let cur = match fs::read(res.join(rel)) { Ok(c) => sha256_hex(&c), Err(_) => continue };
            let written = [format!("{kind}_patched_sha256"), format!("{kind}_legacy_sha256")].iter().any(|k| meta.get(k) == Some(&cur));
            if !written { continue; }
            let b = match fs::read(dir.join(rel)) { Ok(b) if sha256_hex(&b) == *orig => b, _ => continue };
            let dst = backup_path(backup, orig, rel);
            fs::create_dir_all(dst.parent().unwrap()).map_err(|e| format!("创建备份目录失败: {e}"))?;
            fs::write(&dst, &b).map_err(|e| format!("复制旧版备份失败: {e}"))?;
            state.retain(|r| r.rel != *rel);
            state.push(Rec { rel: rel.clone(), orig: orig.clone(), patched: cur, pending: 0 });
            n += 1;
        }
    }
    if n > 0 { save_state(backup, &state)?; println!("LOC_STEP 已接管旧版汉化工具的 {n} 个备份"); }
    Ok(n)
}
fn meta_map(s: &str) -> HashMap<String, String> {
    s.lines().filter_map(|l| l.split_once('=').map(|(a, b)| (a.to_string(), b.trim().to_string()))).collect()
}

/// none = 没汉化过；applied = 汉化生效中；outdated = 游戏更新/修复过，需要重新应用
pub fn status(res: &Path, backup: &Path) -> String {
    let state = load_state(backup);
    let (mut applied, mut changed, mut gone, mut present) = (0, 0, 0, 0);
    for r in &state {
        if !res.join(&r.rel).is_file() { gone += 1; continue; }
        present += 1;
        match fs::read(res.join(&r.rel)).map(|c| sha256_hex(&c)) {
            Ok(s) if r.wrote(&s) => applied += 1,
            Ok(s) if s == r.orig => {}
            _ => changed += 1,
        }
    }
    let v = if changed > 0 || (gone > 0 && applied == 0) { "outdated" } else if applied > 0 && applied == present { "applied" } else if applied > 0 { "partial" } else { "none" };
    format!("\"state\": {}", js(v))
}

// ---------------------------------------------------------------- 汉化

pub struct Options { pub tw: bool, pub compact: bool, pub dry_run: bool, pub preset: Vec<PathBuf>, pub custom: Option<PathBuf>, pub report: Option<PathBuf>, pub known: Vec<PathBuf> }

/// 返回 JSON 片段字段
pub fn localize(res: &Path, backup: &Path, o: &Options) -> Result<String, String> {
    let want = if o.tw { "cht" } else { "jp" };
    // 多个预设按顺序叠加，后面的覆盖前面的
    let mut preset: Option<Preset> = None;
    for p in o.preset.iter().filter(|p| p.is_file()) {
        let n = Preset::load(p)?;
        let base = preset.get_or_insert_with(Preset::default);
        base.merge(n);
    }
    if !o.tw && preset.is_none() { return Err("还没有日服译文预设，请导入星原探测器生成的 preset_cn.tsv".into()); }
    let custom = match &o.custom { Some(p) if p.is_file() => load_custom(p)?, _ => HashMap::new() };
    let conv = if o.tw { Some(Converter::tw2sp()) } else { None };

    println!("LOC_STEP 定位游戏文件…");
    let loc = locate(res, want, true)?;
    let state = load_state(backup);

    println!("LOC_STEP 读取字符串池和语言表…");
    let (pool_raw, pool_sha) = read_original(res, backup, &state, &loc.pool)?;
    // 固定补丁写过、又没有备份可接管时，不能把它当原版备份
    for m in &o.known {
        let meta = meta_map(&fs::read_to_string(m).unwrap_or_default());
        if [meta.get("pool_patched_sha256"), meta.get("pool_legacy_sha256")].contains(&Some(&pool_sha)) {
            return Err("游戏文件是旧版汉化工具写过的状态，但找不到它的备份。请先在游戏内“修复资源”再汉化".into());
        }
    }
    let pool = Pool::from_raw(pool_raw)?;
    let lang = open_lang(&res.join(&loc.lang))?;

    // 备份目录丢了又再次汉化时，不能把汉化过的文件当原版备份
    if !state.iter().any(|r| r.rel == loc.pool) {
        let (mut seen, mut done) = (0usize, 0usize);
        let targets: HashSet<&str> = preset.as_ref().map(|p| p.pool.values().chain(p.rows.values().flat_map(|r| r.values())).map(String::as_str).collect()).unwrap_or_default();
        for k in keys_of(&lang, want) {
            let t = match pool.text(k as usize) { Some(t) if !t.is_ascii() => t, _ => continue };
            seen += 1;
            done += match &conv { Some(c) => (c.convert(t) == t) as usize, None => (targets.contains(t) && !preset.as_ref().unwrap().pool.contains_key(&text_hash(t))) as usize };
        }
        let limit = if conv.is_some() { 90 } else { 30 };
        if seen > 0 && done * 100 > seen * limit { return Err("游戏文本看起来已经处理过，但本工具没有它的备份。请先在游戏内“修复资源”".into()); }
    }

    // 国服官方译文：按 (表名, 行号) 对到当前版本的 key，一个 key 对应多种时取最多的
    let mut official: HashMap<u32, String> = HashMap::new();
    if let Some(p) = &preset {
        let mut votes: HashMap<u32, BTreeMap<String, usize>> = HashMap::new();
        for (table, rows) in lang.get(want).ok_or("语言表缺少目标语言")? {
            let cn = match p.rows.get(table) { Some(c) => c, None => continue };
            for (id, k) in rows { if let Some(t) = cn.get(id) { *votes.entry(*k).or_default().entry(t.clone()).or_default() += 1; } }
        }
        official.extend(votes.into_iter().map(|(k, v)| (k, most_common(v))));
    }

    // 返回 (首选译文, 放不下时的备用译文)
    let translate = |k: u32, s: &str| -> (Option<String>, Option<String>) {
        if let Some(t) = custom.get(s) { return (Some(t.clone()), None); }
        let cn = official.get(&k);
        match &conv {
            Some(c) => {
                let simple = c.convert(s);
                // 两服同一行号的内容可能已经不同：和原句几乎没有共同的字就不采用
                match cn.filter(|t| similar(&simple, t)) { Some(t) => (Some(t.clone()), Some(simple)), None => (Some(simple), None) }
            }
            None => {
                let old = preset.as_ref().and_then(|p| p.pool.get(&text_hash(s))).cloned();
                match cn { Some(t) => (Some(t.clone()), old), None => (old, None) }
            }
        }
    };
    println!("LOC_STEP 匹配译文…");
    let (pool_new, st) = patch_pool(&pool, &lang, want, o.compact, &translate)?;
    let mut files = vec![(loc.pool.clone(), pool.raw.clone(), pool_new)];

    let (mut ui_done, mut ui_long, mut ui_note) = (0, 0, String::new());
    match &loc.ui {
        None => ui_note = "没有找到静态界面文本包".into(),
        Some((rel, off, size)) => {
            println!("LOC_STEP 重建静态界面文本…");
            let (raw, ui_sha) = read_original(res, backup, &state, rel)?;
            for m in &o.known {
                let meta = meta_map(&fs::read_to_string(m).unwrap_or_default());
                if [meta.get("ui_patched_sha256"), meta.get("ui_legacy_sha256")].contains(&Some(&ui_sha)) {
                    return Err("静态界面包是旧版汉化工具写过的状态，但找不到它的备份。请先在游戏内“修复资源”再汉化".into());
                }
            }
            let ui_tr = |k: &str, v: &str| -> (Option<String>, Option<String>) {
                if let Some(t) = custom.get(v) { return (Some(t.clone()), None); }
                let cn = preset.as_ref().and_then(|p| p.ui.get(k));
                match &conv {
                    Some(c) => {
                        let simple = c.convert(v);
                        match cn.filter(|t| similar(&simple, t)) { Some(t) => (Some(t.clone()), Some(simple)), None => (Some(simple), None) }
                    }
                    None => (cn.cloned().or_else(|| preset.as_ref().and_then(|p| p.pool.get(&text_hash(v)).cloned())), None),
                }
            };
            // 静态界面失败不影响正文汉化
            match patch_ui(&raw, *off, *size, want, &ui_tr) {
                Ok((new, c, d)) => { ui_done = c; ui_long = d; if c > 0 { files.push((rel.clone(), raw, new)); } }
                Err(e) => ui_note = format!("静态界面文本未改: {e}"),
            }
        }
    }

    if let Some(path) = &o.report {
        let mut t = String::from("原因\t原文\t译文（填写后保存为手工译文文件即可生效）\n");
        for (why, src, _) in &st.untranslated { t.push_str(&format!("{why}\t{}\t\n", esc(src))); }
        fs::write(path, t).map_err(|e| format!("写未汉化清单失败: {e}"))?;
    }
    let mut reasons: BTreeMap<&str, usize> = BTreeMap::new();
    for (why, _, n) in &st.untranslated { *reasons.entry(*why).or_default() += n; }
    if !o.dry_run { println!("LOC_STEP 备份并写入…"); commit(res, backup, &files)?; }

    let left: Vec<String> = reasons.iter().map(|(k, v)| format!("{}: {v}", js(k))).collect();
    Ok(format!("\"kept_strings\": {}, \"official_keys\": {}, \"dry_run\": {}, \"total_rows\": {}, \"done_rows\": {}, \"translated_keys\": {}, \"moved_keys\": {}, \"ui_done\": {ui_done}, \"ui_too_long\": {ui_long}, \"ui_note\": {}, \"left_rows\": {{{}}}",
        st.kept, official.len(), o.dry_run, st.total_rows, st.rows, st.translated, st.moved, js(&ui_note), left.join(", ")))
}

// ---------------------------------------------------------------- 预设生成

/// 简体化后的原句和国服译文是否像同一句话
fn similar(a: &str, b: &str) -> bool {
    let cjk = |s: &str| s.chars().filter(|c| ('\u{4e00}'..='\u{9fff}').contains(c)).collect::<HashSet<char>>();
    let (x, y) = (cjk(a), cjk(b));
    if x.is_empty() || y.is_empty() { return a == b; }
    x.intersection(&y).count() * 2 >= x.len().min(y.len())
}

fn most_common(v: BTreeMap<String, usize>) -> String {
    v.into_iter().max_by(|a, b| a.1.cmp(&b.1).then_with(|| b.0.cmp(&a.0))).map(|x| x.0).unwrap_or_default()
}

/// 把按固定位置的旧补丁转成按原文匹配的预设。res 里必须是该补丁适配版本的原版文件。
pub fn learn(res: &Path, payload: &Path, out: &Path, backup: &Path) -> Result<String, String> {
    let meta = meta_map(&fs::read_to_string(payload.join("patch_meta.txt")).map_err(|e| format!("读取 patch_meta 失败: {e}"))?);
    let state = load_state(backup);
    let get = |k: &str| meta.get(k).cloned().ok_or_else(|| format!("patch_meta 缺少 {k}"));
    let read = |rel: String, sha: String| -> Result<Vec<u8>, String> {
        if rel.contains("..") { return Err("非法路径".into()); }
        let (d, got) = read_original(res, backup, &state, &rel).map_err(|_| "内置译文适配的是旧版本资源，当前游戏版本对不上".to_string())?;
        if got != sha { return Err("内置译文适配的是旧版本资源，当前游戏版本对不上".into()); }
        Ok(d)
    };
    let pool = Pool::from_raw(read(get("pool_rel")?, get("pool_orig_sha256")?)?)?;
    let ops = fs::read(payload.join("pool_ops.bin")).map_err(|e| e.to_string())?;
    if ops.len() < 16 || &ops[..8] != b"AZPPOOL1" { return Err("pool_ops 损坏".into()); }
    let mut preset = Preset::default();
    let mut votes: HashMap<u64, BTreeMap<String, usize>> = HashMap::new();
    let mut p = 16;
    for _ in 0..le32(&ops, 8)? {
        let key = le32(&ops, p)? as usize; let n = le32(&ops, p + 13)? as usize; p += 17;
        let cn = std::str::from_utf8(ops.get(p..p + n).ok_or("pool_ops 截断")?).map_err(|_| "pool_ops 编码错误")?;
        p += n;
        if let Some(src) = pool.text(key) { *votes.entry(text_hash(src)).or_default().entry(cn.to_string()).or_default() += 1; }
    }
    for (h, v) in votes { preset.pool.insert(h, most_common(v)); }
    let ui_raw = read(get("ui_rel")?, get("ui_orig_sha256")?)?;
    let off: usize = get("ui_seg_offset")?.parse().map_err(|_| "偏移损坏")?;
    let size: usize = get("ui_seg_size")?.parse().map_err(|_| "长度损坏")?;
    let new_seg = fs::read(payload.join("ui_seg.bin")).map_err(|e| e.to_string())?;
    let (a, _) = parse_ufs_segment(ui_raw.get(off..off + size).ok_or("段越界")?)?;
    let (b, _) = parse_ufs_segment(&new_seg)?;
    if let (Some(x), Some(y)) = (parse_ui(&a, "jp"), parse_ui(&b, "jp")) {
        let old: HashMap<String, String> = x.1.into_iter().collect();
        for (k, v) in y.1 { if old.get(&k).map_or(false, |o| *o != v) { preset.ui.insert(k, v); } }
    }
    preset.info.insert("source".into(), format!("builtin-{}", get("jp_version").unwrap_or_default()));
    preset.save(out)?;
    Ok(format!("\"pool_entries\": {}, \"ui_entries\": {}", preset.pool.len(), preset.ui.len()))
}

// ---------------------------------------------------------------- 命令行

/// 位置参数在前，最后一个是结果 json；备份目录和选项见各分支
pub fn cli(args: &[String]) -> i32 {
    let flag = |f: &str| args.iter().any(|a| a == f);
    let all = |f: &str| -> Vec<PathBuf> { args.windows(2).filter(|w| w[0] == f).map(|w| PathBuf::from(&w[1])).collect() };
    let val = |f: &str| all(f).into_iter().next();
    let pos: Vec<PathBuf> = args.iter().skip(2).take_while(|a| !a.starts_with("--")).map(PathBuf::from).collect();
    let need = |n: usize| if pos.len() < n { Err("参数不足".to_string()) } else { Ok(()) };
    let adopt = |res: &Path, backup: &Path| -> Result<(), String> {
        if let Some(l) = val("--legacy-backup") { import_legacy(res, backup, &l)?; }
        Ok(())
    };
    let run = || -> Result<String, String> {
        match args[1].as_str() {
            // localize <tw|jp> <res> <backup> <json>
            "localize" => {
                need(4)?; adopt(&pos[1], &pos[2])?;
                let o = Options { tw: pos[0].as_os_str() == "tw", compact: flag("--compact"), dry_run: flag("--dry-run"), preset: all("--preset"), custom: val("--custom"), report: val("--report"), known: all("--known") };
                localize(&pos[1], &pos[2], &o)
            }
            // unlocalize <res> <backup> <json>
            "unlocalize" => { need(3)?; adopt(&pos[0], &pos[1])?; restore(&pos[0], &pos[1]).map(|m| format!("\"message\": {}", js(&m))) }
            // status <res> <backup> <json>
            "status" => { need(3)?; adopt(&pos[0], &pos[1])?; Ok(status(&pos[0], &pos[1])) }
            // learn <res> <payload> <preset_out> <json> [--backup dir]
            "learn" => {
                need(4)?;
                let b = val("--backup").unwrap_or_else(|| PathBuf::from("."));
                adopt(&pos[0], &b)?;
                learn(&pos[0], &pos[1], &pos[2], &b)
            }
            _ => Err("未知命令".into()),
        }
    };
    let (ok, body) = match run() { Ok(b) => (true, b), Err(e) => (false, format!("\"message\": {}", js(&e))) };
    let json = format!("{{\"ok\": {ok}, {body}}}");
    if let Some(p) = pos.last() { if p.extension().map_or(false, |e| e == "json") { let _ = fs::write(p, &json); } }
    println!("RESULT_JSON_BEGIN\n{json}\nRESULT_JSON_END");
    if ok { 0 } else { 4 }
}
