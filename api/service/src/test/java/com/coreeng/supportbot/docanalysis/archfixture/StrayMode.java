package com.coreeng.supportbot.docanalysis.archfixture;

import com.coreeng.supportbot.docanalysis.archfixture.contextmode.FixtureMode;

class StrayMode implements FixtureMode {
    @Override
    public String choose(String pages) {
        return pages;
    }
}
