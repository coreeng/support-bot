package com.coreeng.supportbot.docanalysis.archfixture.source.alpha;

import com.coreeng.supportbot.docanalysis.archfixture.FixtureBoundary;
import com.coreeng.supportbot.docanalysis.archfixture.contextmode.FixtureMode;
import com.coreeng.supportbot.docanalysis.archfixture.source.alpha.internal.AlphaIndex;

public class AlphaSource implements FixtureBoundary {
    private final AlphaIndex index = new AlphaIndex();
    private final FixtureMode mode;

    public AlphaSource(FixtureMode mode) {
        this.mode = mode;
    }

    @Override
    public String answer() {
        return mode.choose(index.lookup());
    }
}
