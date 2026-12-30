use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::Instant;

use sha2::{Digest, Sha256};

use super::common::mmap_xor_inplace;
use super::{js, jss};

const POOL_MAGIC: &[u8; 8] = b"AZPPOOL1";

fn sha256_hex(data: &[u8]) -> String {
    let mut h = Sha256::new();
    h.update(data);
    h.finalize().iter().map(|b| format!("{:02x}", b)).collect()
}
fn crc32(data: &[u8]) -> u32 {
    let mut h = crc32fast::Hasher::new();
    h.update(data);
    h.finalize()
}

// ---------------- CRC32 GF(2) balancing (port of azptool CrcFix) ----------------
const fn make_crc_table() -> [u32; 256] {
    let mut t = [0u32; 256];
    let mut i = 0usize;
    while i < 256 {
        let mut c = i as u32;
        let mut k = 0;
        while k < 8 { c = (c >> 1) ^ if (c & 1) != 0 { 0xEDB88320 } else { 0 }; k += 1; }
        t[i] = c; i += 1;
    }
    t
}
const CRC_TABLE: [u32; 256] = make_crc_table();
fn crc_adv(state: u32, b: u8) -> u32 { (state >> 8) ^ CRC_TABLE[((state ^ b as u32) & 0xFF) as usize] }

#[derive(Clone, Copy)]
struct GfMat { cols: [u32; 32] }
impl GfMat {
    fn ident() -> GfMat { let mut c = [0u32; 32]; for i in 0..32 { c[i] = 1u32 << i; } GfMat { cols: c } }
    fn apply(&self, mut v: u32) -> u32 {
        let mut r = 0u32; let mut i = 0usize;
        while v != 0 { if (v & 1) != 0 { r ^= self.cols[i]; } v >>= 1; i += 1; }
        r
    }
    fn mul(&self, o: &GfMat) -> GfMat {
        let mut c = [0u32; 32]; for i in 0..32 { c[i] = self.apply(o.cols[i]); } GfMat { cols: c }
    }
    fn pow(&self, mut n: u64) -> GfMat {
        let mut r = GfMat::ident(); let mut b = *self;
        while n > 0 {
            if (n & 1) != 0 { r = r.mul(&b); }
            n >>= 1;
            if n > 0 { b = b.mul(&b); }
        }
        r
    }
}

pub(crate) fn crcfix_patch(data: &mut [u8], target: u32, pos: usize) -> bool {
    if pos + 4 > data.len() { return false; }
    let tail_len = (data.len() - pos - 4) as u64;
    let mut tcols = [0u32; 32];
    for i in 0..32 { tcols[i] = crc_adv(1u32 << i, 0); }
    let tmat = GfMat { cols: tcols };
    let mut base = [0u32; 32];
    for i in 0..32 {
        let m = tmat.pow(3 - (i as u64 / 8));
        base[i] = m.apply(CRC_TABLE[1usize << (i % 8)]);
    }
    let tt = tmat.pow(tail_len);
    let mut cols = [0u32; 32];
    for i in 0..32 { cols[i] = tt.apply(base[i]); }
    let saved = [data[pos], data[pos+1], data[pos+2], data[pos+3]];
    data[pos..pos+4].fill(0);
    let z = crc32(data);
    data[pos..pos+4].copy_from_slice(&saved);
    let rhs = target ^ z;
    let mut rows = [0u64; 32];
    for r in 0..32 {
        let mut mask = 0u64;
        for col in 0..32 { if ((cols[col] >> r) & 1) != 0 { mask |= 1u64 << col; } }
        if ((rhs >> r) & 1) != 0 { mask |= 1u64 << 32; }
        rows[r] = mask;
    }
    let mut where_ = [-1i32; 32];
    let mut row = 0usize;
    for col in 0..32 {
        let bit = 1u64 << col;
        let mut piv: Option<usize> = None;
        for r in row..32 { if (rows[r] & bit) != 0 { piv = Some(r); break; } }
        let p = match piv { Some(p) => p, None => continue };
        rows.swap(row, p);
        let pr = rows[row];
        for r in 0..32 { if r != row && (rows[r] & bit) != 0 { rows[r] ^= pr; } }
        where_[col] = row as i32; row += 1;
    }
    let mut x = 0u32;
    for col in 0..32 { let w = where_[col]; if w >= 0 && ((rows[w as usize] >> 32) & 1) != 0 { x |= 1u32 << col; } }
    let mut chk = 0u32;
    for col in 0..32 { if ((x >> col) & 1) != 0 { chk ^= cols[col]; } }
    if chk != rhs { return false; }
    data[pos..pos+4].copy_from_slice(&x.to_le_bytes());
    crc32(data) == target
}


// ---------------- metadata / payload ----------------
fn read_meta(dir: &Path) -> Result<HashMap<String, String>, String> {
    let s = fs::read_to_string(dir.join("patch_meta.txt")).map_err(|e| format!("读取 patch_meta.txt 失败: {e}"))?;
    let mut m = HashMap::new();
    for line in s.lines() {
        let line = line.trim(); if line.is_empty() || line.starts_with('#') { continue; }
        if let Some((k, v)) = line.split_once('=') { m.insert(k.trim().to_string(), v.trim().to_string()); }
    }
    if m.get("magic") != Some(&"AZPTFPATCH1".to_string()) { return Err("补丁载荷 magic 不匹配".into()); }
    Ok(m)
}
fn mget<'a>(m: &'a HashMap<String, String>, k: &str) -> Result<&'a str, String> { m.get(k).map(|s| s.as_str()).ok_or_else(|| format!("patch_meta.txt 缺少字段 {k}")) }
fn mget_u64(m: &HashMap<String, String>, k: &str) -> Result<u64, String> { mget(m, k)?.parse::<u64>().map_err(|e| format!("字段 {k} 不是整数: {e}")) }

struct PoolOp { key: u32, mode: u8, dest: u32, cap: u32, text_off: usize, text_len: usize }
struct Payload { meta: HashMap<String, String>, ops_raw: Vec<u8>, ops: Vec<PoolOp>, pad_pos: usize, ui_seg: Vec<u8> }

fn load_payload(dir: &Path) -> Result<Payload, String> {
    let meta = read_meta(dir)?;
    let ops_raw = fs::read(dir.join("pool_ops.bin")).map_err(|e| format!("读取 pool_ops.bin 失败: {e}"))?;
    if ops_raw.len() < 16 || &ops_raw[..8] != POOL_MAGIC { return Err("pool_ops.bin magic 错误".into()); }
    let count = u32::from_le_bytes(ops_raw[8..12].try_into().unwrap()) as usize;
    let pad_pos = u32::from_le_bytes(ops_raw[12..16].try_into().unwrap()) as usize;
    if count as u64 != mget_u64(&meta, "pool_ops_count")? { return Err("pool_ops 条目数不匹配".into()); }
    if pad_pos as u64 != mget_u64(&meta, "pool_pad_pos")? { return Err("pool_pad_pos 不匹配".into()); }
    let mut pos = 16usize; let mut ops = Vec::with_capacity(count);
    for _ in 0..count {
        if pos + 17 > ops_raw.len() { return Err("pool_ops 截断".into()); }
        let key = u32::from_le_bytes(ops_raw[pos..pos+4].try_into().unwrap());
        let mode = ops_raw[pos+4];
        let dest = u32::from_le_bytes(ops_raw[pos+5..pos+9].try_into().unwrap());
        let cap = u32::from_le_bytes(ops_raw[pos+9..pos+13].try_into().unwrap());
        let tlen = u32::from_le_bytes(ops_raw[pos+13..pos+17].try_into().unwrap()) as usize;
        pos += 17;
        if mode > 1 || tlen as u32 > cap || pos + tlen > ops_raw.len() { return Err("pool_ops 记录损坏".into()); }
        ops.push(PoolOp { key, mode, dest, cap, text_off: pos, text_len: tlen });
        pos += tlen;
    }
    if pos != ops_raw.len() { return Err(format!("pool_ops 尾部有多余字节 {}", ops_raw.len() - pos)); }
    let ui_seg = fs::read(dir.join("ui_seg.bin")).map_err(|e| format!("读取 ui_seg.bin 失败: {e}"))?;
    if ui_seg.len() as u64 != mget_u64(&meta, "ui_seg_size")? { return Err("ui_seg.bin 大小不匹配".into()); }
    if sha256_hex(&ui_seg) != mget(&meta, "ui_seg_sha256")? { return Err("ui_seg.bin SHA-256 不匹配".into()); }
    Ok(Payload { meta, ops_raw, ops, pad_pos, ui_seg })
}

struct FileState { size: u64, crc: u32, sha: String }
fn file_state(path: &Path) -> Result<FileState, String> {
    let b = fs::read(path).map_err(|e| format!("读取 {} 失败: {e}", path.display()))?;
    Ok(FileState { size: b.len() as u64, crc: crc32(&b), sha: sha256_hex(&b) })
}

fn build_patched_pool(payload: &Payload, buf: &mut Vec<u8>) -> Result<(), String> {
    let meta = &payload.meta;
    let expected_size = mget_u64(meta, "pool_size")?;
    if buf.len() as u64 != expected_size { return Err(format!("字符串池大小不符: {} != {}", buf.len(), expected_size)); }
    mmap_xor_inplace(buf)?;
    let hs = u32::from_le_bytes(buf[4120..4124].try_into().unwrap()) as usize;
    let meta_off = 4120usize.checked_add(hs).ok_or("pool meta offset overflow")?;
    if meta_off + 20 > buf.len() { return Err("pool meta out of range".into()); }
    let offset_start = u32::from_le_bytes(buf[meta_off+8..meta_off+12].try_into().unwrap()) as usize;
    let string_start = u32::from_le_bytes(buf[meta_off+12..meta_off+16].try_into().unwrap()) as usize;
    let count = u32::from_le_bytes(buf[meta_off+16..meta_off+20].try_into().unwrap()) as usize;
    if offset_start + 4 * count > buf.len() || string_start > buf.len() { return Err("pool index out of range".into()); }
    for op in &payload.ops {
        let pos = op.dest as usize;
        let cap = op.cap as usize;
        if pos < 4120 || pos + 4 + cap > buf.len() { return Err(format!("pool op dest out of range: {}", pos)); }
        let text = &payload.ops_raw[op.text_off..op.text_off + op.text_len];
        buf[pos..pos+4].copy_from_slice(&(text.len() as i32).to_le_bytes());
        buf[pos+4..pos+4+text.len()].copy_from_slice(text);
        buf[pos+4+text.len()..pos+4+cap].fill(0);
        if op.mode == 1 {
            let key = op.key as usize; if key >= count { return Err(format!("pool op key out of range: {key}")); }
            let off_pos = offset_start + key * 4;
            buf[off_pos..off_pos+4].copy_from_slice(&op.dest.to_le_bytes());
        }
    }
    mmap_xor_inplace(buf)?;
    let target_crc = u32::from_str_radix(mget(meta, "pool_crc32")?, 16).map_err(|e| format!("pool_crc32: {e}"))?;
    if crc32(buf) != target_crc {
        if !crcfix_patch(buf, target_crc, payload.pad_pos) { return Err("CRC32 配平失败".into()); }
    }
    if crc32(buf) != target_crc { return Err("CRC32 配平后仍不一致".into()); }
    let want_sha = mget(meta, "pool_patched_sha256")?; let got = sha256_hex(buf);
    if got != want_sha { return Err(format!("字符串池补丁 SHA 不匹配: got {got}, want {want_sha}")); }
    Ok(())
}

fn build_patched_ui(payload: &Payload, buf: &mut Vec<u8>) -> Result<(), String> {
    let meta = &payload.meta;
    let expected_size = mget_u64(meta, "ui_size")?;
    if buf.len() as u64 != expected_size { return Err(format!("静态 UI 文件大小不符: {} != {}", buf.len(), expected_size)); }
    let seg_off = mget_u64(meta, "ui_seg_offset")? as usize;
    let seg_size = mget_u64(meta, "ui_seg_size")? as usize;
    if payload.ui_seg.len() != seg_size || seg_off + seg_size > buf.len() { return Err("静态 UI 段位置超出范围".into()); }
    buf[seg_off..seg_off+seg_size].copy_from_slice(&payload.ui_seg);
    let target_crc = u32::from_str_radix(mget(meta, "ui_crc32")?, 16).map_err(|e| format!("ui_crc32: {e}"))?;
    if crc32(buf) != target_crc { return Err("静态 UI 重建后 CRC32 不一致".into()); }
    let want_sha = mget(meta, "ui_patched_sha256")?; let got = sha256_hex(buf);
    if got != want_sha { return Err(format!("静态 UI 补丁 SHA 不匹配: got {got}, want {want_sha}")); }
    Ok(())
}

fn safe_rel(rel: &str) -> Result<PathBuf, String> {
    let p = PathBuf::from(rel);
    if p.is_absolute() || rel.contains("..") || rel.contains('\\') { return Err(format!("非法相对路径: {rel}")); }
    Ok(p)
}
fn copy_verified(src: &Path, dst: &Path, want_sha: &str, want_size: u64) -> Result<(), String> {
    if let Some(parent) = dst.parent() { fs::create_dir_all(parent).map_err(|e| format!("create_dir_all {}: {e}", parent.display()))?; }
    if dst.is_file() {
        let st = file_state(dst)?;
        if st.sha == want_sha && st.size == want_size { return Ok(()); }
        return Err(format!("备份文件已存在但内容不匹配: {}", dst.display()));
    }
    let b = fs::read(src).map_err(|e| format!("读取 {} 失败: {e}", src.display()))?;
    if b.len() as u64 != want_size || sha256_hex(&b) != want_sha { return Err(format!("源文件与预期原版不一致，终止: {}", src.display())); }
    let mut f = File::create(dst).map_err(|e| format!("创建备份 {} 失败: {e}", dst.display()))?;
    f.write_all(&b).map_err(|e| format!("写备份 {} 失败: {e}", dst.display()))?;
    f.sync_all().ok();
    Ok(())
}

struct PatchResult { status: String, message: String, pool_rel: String, ui_rel: String, pool_size: u64, pool_crc: u32, pool_sha_before: String, pool_sha_after: String, ui_size: u64, ui_crc: u32, ui_sha_before: String, ui_sha_after: String, ops: usize }

fn run_patch(res_root: &Path, payload_dir: &Path, backup_dir: &Path) -> Result<PatchResult, String> {
    let payload = load_payload(payload_dir)?;
    let m = &payload.meta;
    let target_label = m.get("edition_label").cloned().unwrap_or_else(|| "日服".to_string());
    let pool_rel = mget(m, "pool_rel")?.to_string(); let ui_rel = mget(m, "ui_rel")?.to_string();
    let pool_relp = safe_rel(&pool_rel)?; let ui_relp = safe_rel(&ui_rel)?;
    let pool_path = res_root.join(&pool_relp); let ui_path = res_root.join(&ui_relp);
    if !pool_path.is_file() { return Err(format!("找不到{}字符串池: {}", target_label, pool_path.display())); }
    if !ui_path.is_file() { return Err(format!("找不到{}静态 UI 包: {}", target_label, ui_path.display())); }
    let pst = file_state(&pool_path)?; let ust = file_state(&ui_path)?;
    let pool_orig_sha = mget(m, "pool_orig_sha256")?.to_string(); let pool_pat_sha = mget(m, "pool_patched_sha256")?.to_string();
    let ui_orig_sha = mget(m, "ui_orig_sha256")?.to_string(); let ui_pat_sha = mget(m, "ui_patched_sha256")?.to_string();
    let pool_size = mget_u64(m, "pool_size")?; let ui_size = mget_u64(m, "ui_size")?;
    let pool_crc = u32::from_str_radix(mget(m, "pool_crc32")?, 16).unwrap(); let ui_crc = u32::from_str_radix(mget(m, "ui_crc32")?, 16).unwrap();
    if pst.size != pool_size || ust.size != ui_size { return Err(format!("目标文件大小不匹配（可能是新版本）: pool {}/{}, ui {}/{}", pst.size, pool_size, ust.size, ui_size)); }
    if pst.sha == pool_pat_sha && ust.sha == ui_pat_sha {
        return Ok(PatchResult { status: "already_patched".into(), message: format!("{}文件已经是本补丁版本", target_label), pool_rel, ui_rel, pool_size, pool_crc, pool_sha_before: pool_pat_sha.clone(), pool_sha_after: pool_pat_sha, ui_size, ui_crc, ui_sha_before: ui_pat_sha.clone(), ui_sha_after: ui_pat_sha, ops: payload.ops.len() });
    }
    let legacy_pool_sha = m.get("pool_legacy_sha256").cloned().unwrap_or_default();
    let legacy_ui_sha = m.get("ui_legacy_sha256").cloned().unwrap_or_default();
    let pool_is_orig = pst.sha == pool_orig_sha;
    let ui_is_orig = ust.sha == ui_orig_sha;
    let pool_is_legacy = !legacy_pool_sha.is_empty() && pst.sha == legacy_pool_sha;
    let ui_is_legacy = !legacy_ui_sha.is_empty() && ust.sha == legacy_ui_sha;
    if !(pool_is_orig || pool_is_legacy) || !(ui_is_orig || ui_is_legacy) {
        return Err(format!("目标文件内容与预期{}原版不一致，未修改任何文件。pool sha={}… ui sha={}…", target_label, &pst.sha[..16.min(pst.sha.len())], &ust.sha[..16.min(ust.sha.len())]));
    }
    let upgrading = pool_is_legacy || ui_is_legacy;
    if upgrading { println!("PATCH_STEP 检测到旧版补丁状态，使用原始备份重建修复补丁…"); }
    println!("PATCH_STEP 校验原版文件通过，构建补丁（字符串池 {} 条操作）…", payload.ops.len());
    let mut pool_buf = if pool_is_legacy {
        let bp = backup_dir.join(&pool_relp);
        let b = fs::read(&bp).map_err(|_| format!("检测到旧版补丁，但找不到原版字符串池备份: {}", bp.display()))?;
        if b.len() as u64 != pool_size || sha256_hex(&b) != pool_orig_sha { return Err("旧版补丁迁移所需字符串池备份校验失败".into()); }
        b
    } else { fs::read(&pool_path).map_err(|e| format!("读取字符串池失败: {e}"))? };
    build_patched_pool(&payload, &mut pool_buf)?;
    let mut ui_buf = if ui_is_legacy {
        let bu = backup_dir.join(&ui_relp);
        let b = fs::read(&bu).map_err(|_| format!("检测到旧版补丁，但找不到原版静态 UI 备份: {}", bu.display()))?;
        if b.len() as u64 != ui_size || sha256_hex(&b) != ui_orig_sha { return Err("旧版补丁迁移所需静态 UI 备份校验失败".into()); }
        b
    } else { fs::read(&ui_path).map_err(|e| format!("读取静态 UI 包失败: {e}"))? };
    build_patched_ui(&payload, &mut ui_buf)?;
    println!("PATCH_STEP 补丁构建完成，写入备份…");
    // backups
    fs::create_dir_all(backup_dir).map_err(|e| format!("创建备份目录失败: {e}"))?;
    let pool_backup = backup_dir.join(&pool_relp); let ui_backup = backup_dir.join(&ui_relp);
    copy_verified(&pool_path, &pool_backup, &pool_orig_sha, pool_size)?;
    copy_verified(&ui_path, &ui_backup, &ui_orig_sha, ui_size)?;
    let _ = fs::copy(payload_dir.join("patch_meta.txt"), backup_dir.join("patch_meta.txt"));
    // write targets
    let rollback = || { let _ = fs::copy(&pool_backup, &pool_path); let _ = fs::copy(&ui_backup, &ui_path); };
    if let Err(e) = fs::write(&pool_path, &pool_buf) { rollback(); return Err(format!("写入字符串池失败，已尝试回滚: {e}")); }
    if let Err(e) = fs::write(&ui_path, &ui_buf) { rollback(); return Err(format!("写入静态 UI 包失败，已尝试回滚: {e}")); }
    // final verify
    let p2 = file_state(&pool_path)?; let u2 = file_state(&ui_path)?;
    if p2.size != pool_size || p2.crc != pool_crc || p2.sha != pool_pat_sha || u2.size != ui_size || u2.crc != ui_crc || u2.sha != ui_pat_sha {
        rollback(); return Err("写入后校验失败，已回滚到原版".into());
    }
    let msg = format!("{}文本写入完成{}", target_label, if upgrading { "（已从旧版补丁迁移）" } else { "" });
    Ok(PatchResult { status: "patched".into(), message: msg, pool_rel, ui_rel, pool_size, pool_crc, pool_sha_before: pst.sha, pool_sha_after: pool_pat_sha, ui_size, ui_crc, ui_sha_before: ust.sha, ui_sha_after: ui_pat_sha, ops: payload.ops.len() })
}

fn run_restore(res_root: &Path, payload_dir: &Path, backup_dir: &Path) -> Result<PatchResult, String> {
    let payload = load_payload(payload_dir)?; let m = &payload.meta;
    let target_label = m.get("edition_label").cloned().unwrap_or_else(|| "日服".to_string());
    let pool_rel = mget(m, "pool_rel")?.to_string(); let ui_rel = mget(m, "ui_rel")?.to_string();
    let pool_relp = safe_rel(&pool_rel)?; let ui_relp = safe_rel(&ui_rel)?;
    let pool_path = res_root.join(&pool_relp); let ui_path = res_root.join(&ui_relp);
    let pool_backup = backup_dir.join(&pool_relp); let ui_backup = backup_dir.join(&ui_relp);
    let pool_orig_sha = mget(m, "pool_orig_sha256")?.to_string(); let pool_pat_sha = mget(m, "pool_patched_sha256")?.to_string();
    let ui_orig_sha = mget(m, "ui_orig_sha256")?.to_string(); let ui_pat_sha = mget(m, "ui_patched_sha256")?.to_string();
    let pool_size = mget_u64(m, "pool_size")?; let ui_size = mget_u64(m, "ui_size")?;
    let pool_crc = u32::from_str_radix(mget(m, "pool_crc32")?, 16).unwrap(); let ui_crc = u32::from_str_radix(mget(m, "ui_crc32")?, 16).unwrap();
    let pb = file_state(&pool_backup).map_err(|_| format!("找不到字符串池备份: {}", pool_backup.display()))?;
    let ub = file_state(&ui_backup).map_err(|_| format!("找不到静态 UI 包备份: {}", ui_backup.display()))?;
    if pb.size != pool_size || pb.crc != pool_crc || pb.sha != pool_orig_sha { return Err("字符串池备份校验失败".into()); }
    if ub.size != ui_size || ub.crc != ui_crc || ub.sha != ui_orig_sha { return Err("静态 UI 包备份校验失败".into()); }
    let pst = file_state(&pool_path).unwrap_or(FileState{size:0,crc:0,sha:String::new()}); let ust = file_state(&ui_path).unwrap_or(FileState{size:0,crc:0,sha:String::new()});
    let legacy_pool_sha = m.get("pool_legacy_sha256").cloned().unwrap_or_default();
    let legacy_ui_sha = m.get("ui_legacy_sha256").cloned().unwrap_or_default();
    let pool_known = pst.sha == pool_orig_sha || pst.sha == pool_pat_sha || (!legacy_pool_sha.is_empty() && pst.sha == legacy_pool_sha);
    let ui_known = ust.sha == ui_orig_sha || ust.sha == ui_pat_sha || (!legacy_ui_sha.is_empty() && ust.sha == legacy_ui_sha);
    if !pool_known || !ui_known {
        return Err(format!("当前{}文件不属于该补丁适配的版本，拒绝还原，避免覆盖新版游戏资源", target_label));
    }
    if pst.sha == pool_orig_sha && ust.sha == ui_orig_sha { return Ok(PatchResult{status:"already_original".into(),message:format!("{}文件已经是原版", target_label),pool_rel,ui_rel,pool_size,pool_crc,pool_sha_before:pool_orig_sha.clone(),pool_sha_after:pool_orig_sha,ui_size,ui_crc,ui_sha_before:ui_orig_sha.clone(),ui_sha_after:ui_orig_sha,ops:0}); }
    let pb_buf = fs::read(&pool_backup).map_err(|e| format!("读取字符串池备份失败: {e}"))?; let ub_buf = fs::read(&ui_backup).map_err(|e| format!("读取静态 UI 备份失败: {e}"))?;
    fs::write(&pool_path, &pb_buf).map_err(|e| format!("写回字符串池失败: {e}"))?;
    fs::write(&ui_path, &ub_buf).map_err(|e| format!("写回静态 UI 失败: {e}"))?;
    let p2 = file_state(&pool_path)?; let u2 = file_state(&ui_path)?;
    if p2.sha != pool_orig_sha || u2.sha != ui_orig_sha || p2.size != pool_size || u2.size != ui_size || p2.crc != pool_crc || u2.crc != ui_crc { return Err("恢复后校验失败".into()); }
    Ok(PatchResult{status:"restored".into(),message:format!("已从备份恢复{}原文件", target_label),pool_rel,ui_rel,pool_size,pool_crc,pool_sha_before:pool_pat_sha,pool_sha_after:pool_orig_sha,ui_size,ui_crc,ui_sha_before:ui_pat_sha,ui_sha_after:ui_orig_sha,ops:0})
}

fn result_json(ok: bool, status: &str, message: &str, r: Option<&PatchResult>, backup_dir: &str, extra: &str) -> String {
    let mut o = String::new();
    o.push_str(&format!("{{\"ok\": {}, \"status\": {}, \"message\": {}", if ok { "true" } else { "false" }, js(status), js(message)));
    if let Some(x) = r {
        o.push_str(&format!(", \"pool_rel\": {}, \"ui_rel\": {}, \"pool_size\": {}, \"pool_crc32\": \"{:08x}\", \"pool_sha_before\": {}, \"pool_sha_after\": {}, \"ui_size\": {}, \"ui_crc32\": \"{:08x}\", \"ui_sha_before\": {}, \"ui_sha_after\": {}, \"ops\": {}",
            js(&x.pool_rel), js(&x.ui_rel), x.pool_size, x.pool_crc, js(&x.pool_sha_before), js(&x.pool_sha_after), x.ui_size, x.ui_crc, js(&x.ui_sha_before), js(&x.ui_sha_after), x.ops));
    }
    o.push_str(&format!(", \"backup_dir\": {}{}}}", js(backup_dir), extra));
    o
}

fn emit_result(json: &str, out_json: &Path) {
    if let Some(parent) = out_json.parent() { let _ = fs::create_dir_all(parent); }
    let _ = fs::write(out_json, json);
    println!("RESULT_JSON_BEGIN"); println!("{}", json); println!("RESULT_JSON_END");
}

pub fn cli_patch(args: &[String]) -> i32 {
    if args.len() < 6 { eprintln!("usage: azp_scan patch <res_root> <payload_dir> <backup_dir> <out_json>"); return 2; }
    let t0 = Instant::now();
    let res_root = PathBuf::from(&args[2]); let payload_dir = PathBuf::from(&args[3]); let backup_dir = PathBuf::from(&args[4]); let out_json = PathBuf::from(&args[5]);
    println!("PATCH_START res={} payload={}", jss(&res_root.to_string_lossy()), jss(&payload_dir.to_string_lossy()));
    match run_patch(&res_root, &payload_dir, &backup_dir) {
        Ok(r) => {
            let j = result_json(true, &r.status, &r.message, Some(&r), &backup_dir.to_string_lossy(), &format!(", \"elapsed_ms\": {}", t0.elapsed().as_millis()));
            emit_result(&j, &out_json);
            println!("PATCH_DONE status={} elapsed_ms={}", r.status, t0.elapsed().as_millis());
            if r.status == "already_patched" { 0 } else { 0 }
        },
        Err(e) => { let j = result_json(false, "error", &e, None, &backup_dir.to_string_lossy(), &format!(", \"elapsed_ms\": {}", t0.elapsed().as_millis())); emit_result(&j, &out_json); println!("PATCH_FAILED {}", e); 4 },
    }
}

pub fn cli_restore(args: &[String]) -> i32 {
    if args.len() < 6 { eprintln!("usage: azp_scan restore <res_root> <payload_dir> <backup_dir> <out_json>"); return 2; }
    let t0 = Instant::now();
    let res_root = PathBuf::from(&args[2]); let payload_dir = PathBuf::from(&args[3]); let backup_dir = PathBuf::from(&args[4]); let out_json = PathBuf::from(&args[5]);
    println!("RESTORE_START res={}", jss(&res_root.to_string_lossy()));
    match run_restore(&res_root, &payload_dir, &backup_dir) {
        Ok(r) => { let j = result_json(true, &r.status, &r.message, Some(&r), &backup_dir.to_string_lossy(), &format!(", \"elapsed_ms\": {}", t0.elapsed().as_millis())); emit_result(&j, &out_json); println!("RESTORE_DONE status={}", r.status); 0 },
        Err(e) => { let j = result_json(false, "error", &e, None, &backup_dir.to_string_lossy(), &format!(", \"elapsed_ms\": {}", t0.elapsed().as_millis())); emit_result(&j, &out_json); println!("RESTORE_FAILED {}", e); 4 },
    }
}
