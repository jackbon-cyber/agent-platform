package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import io.github.itaudio.agentplatform.server.config.PlatformServerProperties;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 部署拓扑查询接口。
 *
 * <p><b>为什么运维需要能查「现在跑的是哪一套」</b>：
 * 「17 层」与「几个部署单元」是两个维度的事 ——
 * 部署单元是打包决策，会随企业运维能力与业务量调整。
 * 若不能从运行中的服务直接看到当前装配的是哪一套，
 * 「配了 profile 到底生效没有」就只能靠翻配置文件与重启日志来回答。
 *
 * <p>本接口让这个问题有一次调用就能回答。
 */
@RestController
@RequestMapping("/api/v1/deployment")
public class DeploymentTopologyController {

    /** 平台配置。 */
    private final PlatformServerProperties properties;

    /**
     * 以平台配置构造控制器。
     *
     * @param properties 平台配置
     */
    public DeploymentTopologyController(PlatformServerProperties properties) {
        this.properties = properties;
    }

    /**
     * 部署单元视图。
     *
     * @param unitId         部署单元标识
     * @param unitName       部署单元名称
     * @param deployedLayers 独立部署的层号
     * @param embeddedLayers 以库形式嵌入的层号
     */
    public record UnitView(
            String unitId,
            String unitName,
            List<Integer> deployedLayers,
            List<Integer> embeddedLayers) {
    }

    /**
     * 查询当前生效的部署拓扑。
     *
     * @return profile 标识、描述与部署单元清单
     */
    @GetMapping("/topology")
    public ResponseEntity<Map<String, Object>> topology() {
        DeploymentProfile profile = properties.deploymentProfileOrDefault();
        List<UnitView> units = DeploymentUnit.unitsOf(profile).stream()
                .map(unit -> new UnitView(
                        unit.unitId(),
                        unit.unitName(),
                        unit.deployedLayers(),
                        unit.embeddedLayers()))
                .toList();

        return ResponseEntity.ok(Map.of(
                "profile", profile.name(),
                "profileDescription", profile.description(),
                "coveredLayerCount", profile.coveredLayerCount(),
                "layerToUnit", DeploymentUnit.layerToUnitOf(profile),
                "units", units));
    }
}
