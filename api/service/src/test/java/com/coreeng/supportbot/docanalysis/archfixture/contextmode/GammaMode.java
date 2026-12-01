package com.coreeng.supportbot.docanalysis.archfixture.contextmode;

import com.coreeng.supportbot.docanalysis.archfixture.source.alpha.internal.AlphaIndex;

public class GammaMode implements FixtureMode {
    @Override
    public String choose(String pages) {
        return new AlphaIndex().lookup() + pages;
    }
}
