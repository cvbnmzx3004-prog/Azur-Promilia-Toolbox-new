package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

/** 「一帧小地图 → 位置」的定位器。运行时用 MapTracker；Locator 是 1.3.0024 及以前的单帧定位器，留作回归对照。 */
public interface Positioner {
    Fix update(Frame f, long now);
}
