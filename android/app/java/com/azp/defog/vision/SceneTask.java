package com.azp.defog.vision;

/**
 * 认界面：当前是委托主界面、编队界面、结算弹窗，还是别的什么。
 *
 * 只要整屏的低分辨率缩略图（sampleWidth），不看细节，一次不到 1 毫秒；真正的成本是取帧，由多个任务共用。
 * 认出的界面 id 放在 Outcome.tag 里，谁关心谁来读（体力的节奏切换见 StaminaFlow）。
 *
 * 「现在不在任何已知界面」是最常见的情况，不是故障，所以用 Outcome.none，不记失败、不留证据图。
 */
public final class SceneTask extends VisionTask {

    public static final String ID = "scene";

    /** 取帧时被别的东西盖住的区域（占屏幕宽 / 高的比例 {左,上,右,下}），没有返回 null。浮窗用它告诉界面识别「这几块别看」 */
    public interface MaskSource {
        float[][] rects();
    }

    private final SceneBank bank;
    private final MaskSource maskSource;
    private String last = "";
    private String lastText = "";

    public SceneTask(SceneBank bank, Cadence cadence) {
        this(bank, cadence, null);
    }

    public SceneTask(SceneBank bank, Cadence cadence, MaskSource maskSource) {
        super(cadence);
        this.bank = bank;
        this.maskSource = maskSource;
    }

    @Override public String id() { return ID; }

    @Override public String title() { return "界面"; }

    @Override public Roi roi() { return Roi.FULL; }

    @Override public int sampleWidth() { return SceneGrid.SAMPLE_W; }

    @Override public Outcome run(Frame small, long now) {
        int aspect = SceneGrid.aspect(small.srcW, small.srcH);
        if (!bank.hasModels(aspect)) {
            return Outcome.none("界面：没有这个屏幕比例（" + String.format("%.2f", aspect / 1000.0)
                    + "）的界面特征，请在体力助手里录制");
        }
        boolean[] mask = maskSource == null ? null : SceneGrid.maskOf(maskSource.rects());
        SceneBank.Match m = bank.match(SceneGrid.cells(small), aspect, mask);
        if (m == null) {
            boolean changed = last.length() > 0;
            last = "";
            lastText = "界面：不是已知界面（" + bank.lastScores() + "）";
            Outcome o = Outcome.none(lastText);
            return changed ? o : o;
        }
        boolean changed = !m.id.equals(last);
        last = m.id;
        lastText = "界面：" + m.name + "（" + String.format("%.2f", m.score) + "，门槛 " + String.format("%.2f", m.threshold) + "）";
        return Outcome.found(lastText, changed).withTag(m.id);
    }

    /** 最近一次的判断（界面显示用） */
    public String lastText() {
        return lastText;
    }
}
