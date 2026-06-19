package com.flashledger.infra.mq;

import com.flashledger.common.Result;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端死信重放接口，登录与管理员角色由 AdminInterceptor 校验。
 */
@RestController
@RequestMapping("/api/v1/admin/dlq")
@Profile("!test & !smoke")
public class DlqReplayController {

    private final DlqReplayer replayer;

    public DlqReplayController(DlqReplayer replayer) {
        this.replayer = replayer;
    }

    @PostMapping("/replay")
    public Result<DlqReplayResult> replay(
            @RequestParam(name = "limit", defaultValue = "100") int limit) {
        return Result.ok(replayer.replay(limit));
    }
}