package com.coreeng.supportbot.issuelink;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lets functional tests remove the issues they linked. Only in the test profiles. */
@RestController
@Profile({"functionaltests", "nft"})
@RequestMapping("/test/issue-links")
@RequiredArgsConstructor
public class IssueLinkTestController {
    private final IssueLinkTestService issueLinkTestService;

    @PostMapping("/cleanup")
    public void cleanup(@RequestBody IssuesToCleanUp request) {
        issueLinkTestService.deleteIssues(request.urls());
    }

    public record IssuesToCleanUp(List<String> urls) {}
}
