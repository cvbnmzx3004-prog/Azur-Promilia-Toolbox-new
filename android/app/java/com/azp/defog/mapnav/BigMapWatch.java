package com.azp.defog.mapnav;

/**
 * 大地图自动校准的「什么时候做」：纯状态机，不碰画面、不碰线程，方便在电脑上测试。
 *
 * 流程：
 *   待机 —（连续 2 次看到大地图）→ 校准中 —成功 / 位置不可信→ 已锁定（这一次打开不再校准）
 *                                      └ 没对上 → 等 1.5 秒重试（最多 3 次）→ 放弃（等地图关掉再重来）
 *   已锁定 / 放弃 —（连续 2 次看不到大地图）→ 待机
 * 为什么锁定后不再校准：大地图一打开，镜头以角色为中心；用户一拖动地图，屏幕中心就不是角色了，
 * 这时再校准会把角色「校」到被拖到的地方。所以只在刚打开的那一小段时间里校准，之后一律不动。
 *
 * 兜底：认大地图的线索（米色边框）如果在某台机器上从没出现过，但小地图已经丢了很久，
 * 偶尔（间隔 20 秒起、翻倍、最多 2 分钟）也尝试一次校准。
 */
public final class BigMapWatch {

    public enum Act { NONE, ALIGN }

    /** 一次校准的结局 */
    public enum Verdict {
        /** 对上了，位置和上次定位吻合：可信 */
        ACCEPT,
        /** 对上了，但没有可参照的上次位置（第一次 / 隔了很久）：采用，可信度低一些 */
        ACCEPT_LOW,
        /** 对上了，但和上次位置差得远：可能拖动过地图或刚传送，不采用 */
        REJECT_FAR,
        /** 没对上 */
        FAIL
    }

    public enum State { IDLE, ALIGNING, RETRY_WAIT, LOCKED, GIVEUP }

    public static final int YES_NEEDED = 2, NO_NEEDED = 2, MAX_TRIES = 3;
    public static final long RETRY_MS = 1500, FALLBACK_LOST_MS = 10000, FALLBACK_FIRST_MS = 20000, FALLBACK_MAX_MS = 120000;

    private State st = State.IDLE;
    private int yesRun, noRun, tries;
    private long retryAt;
    private boolean sceneEver, fallbackRun;
    private int fbTries;
    private long fbNext;
    private String last = "";

    public synchronized State state() { return st; }

    public synchronized String lastText() { return last; }

    public synchronized boolean sceneEverSeen() { return sceneEver; }

    public synchronized void reset() {
        st = State.IDLE; yesRun = noRun = tries = 0; fallbackRun = false; last = "";
    }

    /** 每次看过一眼画面之后调：yes = 像不像大地图。返回要不要现在开始校准 */
    public synchronized Act onScene(boolean yes, long now) {
        switch (st) {
            case IDLE:
                if (yes) {
                    noRun = 0;
                    if (++yesRun >= YES_NEEDED) {
                        st = State.ALIGNING; tries = 1; sceneEver = true; fallbackRun = false; yesRun = 0;
                        last = "看到大地图，开始校准";
                        return Act.ALIGN;
                    }
                } else yesRun = 0;
                return Act.NONE;
            case ALIGNING:
                return Act.NONE;
            case RETRY_WAIT:
                if (!yes) {
                    if (++noRun >= NO_NEEDED) reset();
                    return Act.NONE;
                }
                noRun = 0;
                if (now >= retryAt) {
                    st = State.ALIGNING; tries++;
                    last = "第 " + tries + " 次尝试校准";
                    return Act.ALIGN;
                }
                return Act.NONE;
            default:    // LOCKED / GIVEUP
                if (yes) noRun = 0;
                else if (++noRun >= NO_NEEDED) reset();
                return Act.NONE;
        }
    }

    /** 小地图丢了多久（毫秒）。线索从没出现过时，偶尔让它试一次 */
    public synchronized Act onMinimapLost(long lostMs, long now) {
        if (sceneEver || st != State.IDLE || lostMs < FALLBACK_LOST_MS || now < fbNext) return Act.NONE;
        fbTries++;
        fbNext = now + Math.min(FALLBACK_MAX_MS, FALLBACK_FIRST_MS << Math.min(fbTries - 1, 4));
        st = State.ALIGNING; tries = MAX_TRIES; fallbackRun = true;
        last = "小地图丢了 " + lostMs / 1000 + " 秒，试一次大地图校准";
        return Act.ALIGN;
    }

    /** 校准线程做完之后报结果 */
    public synchronized void onResult(Verdict v, long now) {
        if (st != State.ALIGNING) return;
        if (fallbackRun) {                       // 兜底的尝试：不进锁定（没有「地图关了」的信号可以解锁），回待机等下次
            st = State.IDLE; fallbackRun = false;
            last = "兜底校准：" + text(v);
            return;
        }
        if (v == Verdict.FAIL) {
            if (tries < MAX_TRIES) { st = State.RETRY_WAIT; retryAt = now + RETRY_MS; last = "没对上，稍后重试（已试 " + tries + " 次）"; }
            else { st = State.GIVEUP; last = "没对上，放弃这一次（已试 " + tries + " 次）"; }
        } else {
            st = State.LOCKED; last = text(v);
        }
    }

    private static String text(Verdict v) {
        switch (v) {
            case ACCEPT: return "校准成功";
            case ACCEPT_LOW: return "校准成功（没有上次位置可对照，可信度较低）";
            case REJECT_FAR: return "对上了，但和上次位置相差太远（可能拖动过地图），不采用";
            default: return "没对上";
        }
    }

    /**
     * 对齐结果要不要采用。
     *
     * @param distPx      对齐出的角色位置与先验位置的距离（底图像素；被相机夹住的方向用先验，距离只算没夹住的方向）
     * @param priorAgeMs  先验位置多久以前的；负数或 NaN 距离 = 没有先验
     * @param scale       屏幕像素 / 底图像素（对齐结果的缩放）
     * @param screenW     屏幕宽（像素）
     * @param maxPxPerS   角色最快每秒走多少底图像素（飞行 / 骑行）
     */
    public static Verdict judge(boolean matched, double distPx, long priorAgeMs, double scale, int screenW, double maxPxPerS) {
        if (!matched) return Verdict.FAIL;
        if (Double.isNaN(distPx) || priorAgeMs < 0 || priorAgeMs > 30000) return Verdict.ACCEPT_LOW;
        double tol = Math.max(100.0, 0.10 * screenW / Math.max(0.05, scale)) + maxPxPerS * priorAgeMs / 1000.0;
        return distPx <= tol ? Verdict.ACCEPT : Verdict.REJECT_FAR;
    }
}
