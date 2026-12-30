//! LZ4 块格式的高压缩率编码器（哈希链）。lz4_flex 只有快速模式，压出来会超过原段的空间。
const HASH_BITS: u32 = 16;
const MAX_DIST: usize = 65535;
const DEPTH: usize = 256;

fn hash(d: &[u8], i: usize) -> usize {
    (u32::from_le_bytes([d[i], d[i + 1], d[i + 2], d[i + 3]]).wrapping_mul(2654435761) >> (32 - HASH_BITS)) as usize
}
fn put_len(out: &mut Vec<u8>, mut n: usize) {
    while n >= 255 { out.push(255); n -= 255; }
    out.push(n as u8);
}
fn emit(out: &mut Vec<u8>, lit: &[u8], m: Option<(usize, usize)>) {
    let ml = m.map(|(_, l)| l - 4).unwrap_or(0);
    out.push(((lit.len().min(15) as u8) << 4) | ml.min(15) as u8);
    if lit.len() >= 15 { put_len(out, lit.len() - 15); }
    out.extend_from_slice(lit);
    if let Some((dist, _)) = m {
        out.extend_from_slice(&(dist as u16).to_le_bytes());
        if ml >= 15 { put_len(out, ml - 15); }
    }
}

pub fn compress(d: &[u8]) -> Vec<u8> {
    let n = d.len();
    let mut out = Vec::with_capacity(n / 2 + 16);
    let mut head = vec![usize::MAX; 1 << HASH_BITS];
    let mut prev = vec![usize::MAX; n];
    let (mut i, mut anchor, mut filled) = (0usize, 0usize, 0usize);
    // 规范要求：最后 5 字节为字面量，匹配起点距结尾至少 12 字节
    let limit = n.saturating_sub(12);
    let end = n.saturating_sub(5);
    let find = |pos: usize, head: &mut Vec<usize>, prev: &mut Vec<usize>, filled: &mut usize| -> (usize, usize) {
        while *filled < pos { let h = hash(d, *filled); prev[*filled] = head[h]; head[h] = *filled; *filled += 1; }
        let mut best = (0usize, 0usize);
        let mut c = head[hash(d, pos)];
        for _ in 0..DEPTH {
            if c == usize::MAX || pos - c > MAX_DIST { break; }
            let mut l = 0; while pos + l < end && d[c + l] == d[pos + l] { l += 1; }
            if l > best.1 { best = (pos - c, l); }
            c = prev[c];
        }
        best
    };
    while i < limit {
        let (mut dist, mut len) = find(i, &mut head, &mut prev, &mut filled);
        if len < 4 { i += 1; continue; }
        // 惰性匹配：下一个位置更长就让一个字节
        while i + 1 < limit {
            let (d2, l2) = find(i + 1, &mut head, &mut prev, &mut filled);
            if l2 <= len { break; }
            i += 1; dist = d2; len = l2;
        }
        emit(&mut out, &d[anchor..i], Some((dist, len)));
        i += len; anchor = i;
    }
    emit(&mut out, &d[anchor..], None);
    out
}
