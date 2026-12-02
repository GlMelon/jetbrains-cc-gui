package com.github.claudecodegui.cli;

import com.github.claudecodegui.session.runtime.ProviderType;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * 探测名矩阵:CLI 环境检测的每个工具定义,探测名必须与可执行名的单一来源一致。
 * <p>
 * provider id 与可执行名可以不同(minimax→mcode、gemini→agy)。工具定义若用 4 参构造,
 * probeName 会落成 provider id,CLI 环境检测随即探到另一款 CLI 或直接落空,而
 * {@link CliStatusDetector}(走 {@link CliToolId})却能探测成功——两条检测路径结论不一致。
 * 本矩阵按枚举穷举(而非手抄名单),新增 provider 漏登记时在此失败。
 */
public class CliToolDefinitionProbingMatrixTest {

    @Test
    public void everyTool_isProbedByItsProviderTypeCliCommand() {
        for (CliEnvironmentChecker.CliToolDefinition tool : CliEnvironmentChecker.cliTools()) {
            ProviderType type = ProviderType.fromValue(tool.name).orElse(null);
            assertNotNull("CLI 环境检测的工具定义不是已知 provider: " + tool.name, type);
            // findSingleName 自行追加平台后缀(.cmd),故比对平台无关的基础命令名。
            assertEquals(tool.name + " 的探测名应为 ProviderType.cliCommand()",
                    type.cliCommand(), tool.probeName);
        }
    }

    @Test
    public void everyCliToolId_matchesItsToolDefinitionAndProviderType() {
        Map<String, CliEnvironmentChecker.CliToolDefinition> toolByName = new HashMap<>();
        for (CliEnvironmentChecker.CliToolDefinition tool : CliEnvironmentChecker.cliTools()) {
            toolByName.put(tool.name, tool);
        }

        for (CliToolId id : CliToolId.values()) {
            CliEnvironmentChecker.CliToolDefinition tool = toolByName.get(id.getId());
            assertNotNull("CLI 环境检测缺工具定义: " + id.getId(), tool);
            assertEquals(id.getId() + " 的主探测名应为 CliToolId.binaryName",
                    id.getBinaryName(), tool.probeName);
            assertEquals(id.getId() + " 的备用探测名应与 CliToolId.altBinaryName 一致",
                    String.valueOf(id.getAltBinaryName()), String.valueOf(tool.altName));
            // 两张可执行名表(CliToolId 与 ProviderType)必须同值,矩阵才有唯一的比对基准。
            assertEquals(id.getId() + " 的 CliToolId.binaryName 应与 ProviderType.cliCommand() 同值",
                    id.getBinaryName(), ProviderType.fromValue(id.getId()).orElseThrow().cliCommand());
        }
    }
}
