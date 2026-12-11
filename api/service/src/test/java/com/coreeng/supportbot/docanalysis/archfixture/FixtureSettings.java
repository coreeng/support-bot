package com.coreeng.supportbot.docanalysis.archfixture;

public record FixtureSettings(int targetInputTokens, Source source) {

    public record Source(Alpha alpha) {}

    public record Alpha(String repository) {}
}
