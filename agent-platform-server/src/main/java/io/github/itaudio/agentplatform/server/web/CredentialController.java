package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.server.service.CredentialService;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 凭据托管 REST 接口。
 *
 * <p><b>查询接口只返回元信息</b>（名称、类型、版本、时间）——
 * 既不返回明文，也不返回密文。
 * 返回类型 {@link CredentialMetadata} 在结构上就没有承载凭据内容的字段，
 * 因此"查询不返回明文"是类型层面的事实。
 *
 * <p><b>登记与轮换接口接收明文</b>，但服务端立即加密存储 ——
 * 明文不落库、不进日志、不进审计。
 */
@RestController
@RequestMapping("/api/v1/credentials")
public class CredentialController {

    /** 凭据服务。 */
    private final CredentialService credentialService;

    /**
     * 构造控制器。
     *
     * @param credentialService 凭据服务
     */
    public CredentialController(CredentialService credentialService) {
        this.credentialService = credentialService;
    }

    /**
     * 登记一个凭据。
     *
     * @param request 登记请求
     * @return 凭据元信息
     */
    @PostMapping
    public ResponseEntity<CredentialMetadata> store(@RequestBody StoreRequest request) {
        CredentialMetadata metadata = credentialService.store(
                request.name(), request.plaintext(), request.type(), request.actor());
        return ResponseEntity.status(HttpStatus.CREATED).body(metadata);
    }

    /**
     * 查询凭据元信息。
     *
     * @param name 凭据名称
     * @return 凭据元信息；不存在时返回 404
     */
    @GetMapping("/{name}")
    public ResponseEntity<CredentialMetadata> metadata(@PathVariable("name") String name) {
        return credentialService.metadata(name)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 列出全部凭据元信息。
     *
     * @return 凭据元信息列表
     */
    @GetMapping
    public List<CredentialMetadata> list() {
        return credentialService.listMetadata();
    }

    /**
     * 轮换一个凭据。
     *
     * @param name    凭据名称
     * @param request 轮换请求
     * @return 轮换后的凭据元信息
     */
    @PostMapping("/{name}/rotate")
    public CredentialMetadata rotate(
            @PathVariable("name") String name, @RequestBody RotateRequest request) {
        return credentialService.rotate(name, request.plaintext(), request.actor());
    }

    /**
     * 登记凭据请求体。
     *
     * @param name      凭据名称
     * @param plaintext 凭据明文
     * @param type      凭据类型
     * @param actor     操作主体标识
     */
    public record StoreRequest(String name, String plaintext, String type, String actor) {
    }

    /**
     * 轮换凭据请求体。
     *
     * @param plaintext 新的凭据明文
     * @param actor     操作主体标识
     */
    public record RotateRequest(String plaintext, String actor) {
    }
}
