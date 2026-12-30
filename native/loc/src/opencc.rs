//! 台湾繁体 → 大陆简体（等价于 OpenCC 的 tw2sp 规则链）。词典来自 OpenCC（Apache-2.0）。
use std::collections::HashMap;

struct Dict { map: HashMap<&'static str, &'static str>, max: usize }
impl Dict {
    fn load(src: &'static str) -> Dict {
        let mut map = HashMap::new(); let mut max = 1;
        for line in src.lines() {
            let mut it = line.trim_end().split('\t');
            if let (Some(k), Some(v)) = (it.next(), it.next()) {
                // 多个候选时取第一个
                let v = v.split(' ').next().unwrap_or(v);
                max = max.max(k.chars().count()); map.insert(k, v);
            }
        }
        Dict { map, max }
    }
    /// 从 s 开头做最长匹配，返回 (匹配字节数, 替换文本)
    fn prefix(&self, s: &str) -> Option<(usize, &'static str)> {
        let ends: Vec<usize> = s.char_indices().map(|(i, c)| i + c.len_utf8()).take(self.max).collect();
        ends.iter().rev().find_map(|&e| self.map.get(&s[..e]).map(|v| (e, *v)))
    }
}

pub struct Converter { segment: Dict, stages: Vec<Vec<Dict>> }
impl Converter {
    pub fn tw2sp() -> Converter {
        let d = Dict::load;
        Converter {
            segment: d(include_str!("../opencc/TSPhrases.txt")),
            stages: vec![
                vec![d(include_str!("../opencc/TWPhrasesRev.txt")), d(include_str!("../opencc/TWVariantsRevPhrases.txt")), d(include_str!("../opencc/TWVariantsRev.txt"))],
                vec![d(include_str!("../opencc/TSPhrases.txt")), d(include_str!("../opencc/TSCharacters.txt"))],
            ],
        }
    }
    fn stage(dicts: &[Dict], s: &str) -> String {
        let mut out = String::with_capacity(s.len()); let mut p = 0;
        while p < s.len() {
            match dicts.iter().find_map(|d| d.prefix(&s[p..])) {
                Some((n, v)) => { out.push_str(v); p += n; }
                None => { let c = s[p..].chars().next().unwrap(); out.push(c); p += c.len_utf8(); }
            }
        }
        out
    }
    fn chain(&self, s: &str) -> String {
        let mut cur = s.to_string();
        for st in &self.stages { cur = Self::stage(st, &cur); }
        cur
    }
    pub fn convert(&self, s: &str) -> String {
        if s.is_ascii() { return s.to_string(); }
        let mut out = String::with_capacity(s.len()); let mut p = 0; let mut pending = 0;
        while p < s.len() {
            match self.segment.prefix(&s[p..]) {
                Some((n, _)) => {
                    if pending < p { out.push_str(&self.chain(&s[pending..p])); }
                    out.push_str(&self.chain(&s[p..p + n])); p += n; pending = p;
                }
                None => p += s[p..].chars().next().unwrap().len_utf8(),
            }
        }
        if pending < s.len() { out.push_str(&self.chain(&s[pending..])); }
        out
    }
}
