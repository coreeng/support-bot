package com.coreeng.supportbot.docanalysis.archfixture;

import com.coreeng.supportbot.docanalysis.archfixture.contextmode.GammaMode;

public class FixtureReport {
    public String describe() {
        return new GammaMode().choose("report");
    }
}
