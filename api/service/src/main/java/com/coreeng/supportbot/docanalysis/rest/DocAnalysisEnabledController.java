package com.coreeng.supportbot.docanalysis.rest;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Always registered, unlike {@link DocAnalysisController}, so that with the feature off the sidebar
 * gets {@code {"enabled": false}} rather than a 404. It answers by whether that controller exists,
 * so the two cannot disagree.
 */
@RestController
@RequestMapping("/documentation-analysis")
@RequiredArgsConstructor
public class DocAnalysisEnabledController {

    private final ObjectProvider<DocAnalysisController> controller;

    @GetMapping("/enabled")
    public ResponseEntity<DocAnalysisStatusUI> getDocumentationAnalysisEnabled() {
        return ResponseEntity.ok(new DocAnalysisStatusUI(controller.getIfAvailable() != null));
    }
}
