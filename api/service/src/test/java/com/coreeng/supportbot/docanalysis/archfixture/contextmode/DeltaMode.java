package com.coreeng.supportbot.docanalysis.archfixture.contextmode;

import com.coreeng.supportbot.docanalysis.archfixture.FixtureBoundary;
import com.coreeng.supportbot.docanalysis.archfixture.FixtureSettings;

class DeltaMode implements FixtureMode {
    private final FixtureSettings settings;
    private final FixtureBoundary source;

    DeltaMode(FixtureSettings settings, FixtureBoundary source) {
        this.settings = settings;
        this.source = source;
    }

    @Override
    public String choose(String pages) {
        return settings.targetInputTokens() + settings.source().alpha().repository() + source.answer() + pages;
    }
}
