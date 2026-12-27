package com.azp.defog.mapnav;

/**
 * n×n 复数 FFT（n 是 2 的幂，float，原地）。大地图对齐用它把「整屏模板 × 整张底图」的互相关从几十秒压到几十毫秒。
 * 纯 Java，不依赖 android.*。同一个实例不能多线程同时用（里面有行缓冲）。
 */
final class Fft2 {

    final int n;
    private final int log;
    private final float[] cos, sin;
    private final int[] rev;
    private final float[] cr, ci;

    Fft2(int n) {
        if (n < 2 || (n & (n - 1)) != 0) throw new IllegalArgumentException("n 必须是 2 的幂：" + n);
        this.n = n;
        log = 31 - Integer.numberOfLeadingZeros(n);
        cos = new float[n / 2]; sin = new float[n / 2];
        for (int i = 0; i < n / 2; i++) {
            cos[i] = (float) Math.cos(2 * Math.PI * i / n);
            sin[i] = (float) Math.sin(2 * Math.PI * i / n);
        }
        rev = new int[n];
        for (int i = 0; i < n; i++) rev[i] = Integer.reverse(i) >>> (32 - log);
        cr = new float[n * COLS]; ci = new float[n * COLS];
    }

    /** 列变换一次搬 8 列：按行读写底层数组，对缓存友好得多 */
    private static final int COLS = 8;

    /** inverse = true 时结果已经除以 n² */
    void transform(float[] re, float[] im, boolean inverse) {
        for (int y = 0; y < n; y++) line(re, im, y * n, inverse);
        for (int x = 0; x < n; x += COLS) {
            int k = Math.min(COLS, n - x);
            for (int y = 0; y < n; y++) {
                int o = y * n + x;
                for (int c = 0; c < k; c++) { cr[c * n + y] = re[o + c]; ci[c * n + y] = im[o + c]; }
            }
            for (int c = 0; c < k; c++) line(cr, ci, c * n, inverse);
            for (int y = 0; y < n; y++) {
                int o = y * n + x;
                for (int c = 0; c < k; c++) { re[o + c] = cr[c * n + y]; im[o + c] = ci[c * n + y]; }
            }
        }
        if (inverse) {
            float s = 1f / ((float) n * n);
            for (int i = 0; i < re.length; i++) { re[i] *= s; im[i] *= s; }
        }
    }

    private void line(float[] re, float[] im, int o, boolean inverse) {
        for (int i = 0; i < n; i++) {
            int j = rev[i];
            if (j > i) {
                float t = re[o + i]; re[o + i] = re[o + j]; re[o + j] = t;
                t = im[o + i]; im[o + i] = im[o + j]; im[o + j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1, step = n / len;
            for (int s = 0; s < n; s += len) {
                for (int k = 0, w = 0; k < half; k++, w += step) {
                    float wr = cos[w], wi = inverse ? sin[w] : -sin[w];
                    int a = o + s + k, b = a + half;
                    float xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                }
            }
        }
    }
}
