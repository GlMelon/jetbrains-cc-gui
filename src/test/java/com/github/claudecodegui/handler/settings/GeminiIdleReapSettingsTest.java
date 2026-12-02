package com.github.claudecodegui.handler.settings;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.settings.CodemossSettingsService;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * Gemini 空闲收割静默窗口:范围钳制、取整与默认值的唯一实现在后端
 * ({@link CodemossSettingsService#clampGeminiIdleReapMinutes});webview 只做格式校验并原值提交,
 * 输入框按回显刷新,所以这些规则由后端测试守住。
 */
public class GeminiIdleReapSettingsTest {
    private String originalHome;
    private List<String[]> dispatched;
    private FrontendActionContext context;
    private CodemossSettingsService settingsService;

    @Before
    public void setUp() throws Exception {
        originalHome = SettingsHandlerTestFixtures.captureHome();
        SettingsHandlerTestFixtures.useTempHome(Files.createTempDirectory("gemini-idle-reap-home"));
        dispatched = new ArrayList<>();
        settingsService = new CodemossSettingsService();
        context = SettingsHandlerTestFixtures.recordingContext(settingsService, dispatched);
    }

    @After
    public void tearDown() throws Exception {
        SettingsHandlerTestFixtures.restoreHome(originalHome);
    }

    @Test
    public void clampMapsInvalidValuesToTheDefault() {
        int expected = CodemossSettingsService.DEFAULT_GEMINI_IDLE_REAP_MINUTES;
        assertEquals(expected, CodemossSettingsService.clampGeminiIdleReapMinutes(Double.NaN));
        assertEquals(expected, CodemossSettingsService.clampGeminiIdleReapMinutes(Double.POSITIVE_INFINITY));
        assertEquals(expected, CodemossSettingsService.clampGeminiIdleReapMinutes(Double.NEGATIVE_INFINITY));
    }

    @Test
    public void clampDisablesOnZeroAndNegatives() {
        assertEquals(0, clamp(-3));
        assertEquals(0, clamp(-0.9));
        assertEquals(0, clamp(0));
    }

    @Test
    public void clampRoundsPositiveFractionsUpToOne() {
        // (0,1) 的小数向上取整为 1:小数草稿不得静默关闭看门狗。
        assertEquals(1, clamp(0.5));
        assertEquals(1, clamp(0.2));
    }

    @Test
    public void clampTruncatesToWholeMinutesInsideTheWindow() {
        assertEquals(30, clamp(30));
        assertEquals(45, clamp(45.9));
        assertEquals(1439, clamp(1439.7));
    }

    @Test
    public void clampCapsAtTheUpperBound() {
        assertEquals(CodemossSettingsService.MAX_GEMINI_IDLE_REAP_MINUTES, clamp(1440));
        assertEquals(CodemossSettingsService.MAX_GEMINI_IDLE_REAP_MINUTES, clamp(99_999));
    }

    @Test
    public void getterFallsBackToTheDefaultWhenNothingIsConfigured() throws Exception {
        assertEquals(CodemossSettingsService.DEFAULT_GEMINI_IDLE_REAP_MINUTES,
                settingsService.getGeminiIdleReapMinutes());
    }

    @Test
    public void setterClampsPersistsAndGetterReadsBack() throws Exception {
        settingsService.setGeminiIdleReapMinutes(-5);
        assertEquals(0, settingsService.getGeminiIdleReapMinutes());

        settingsService.setGeminiIdleReapMinutes(2000);
        assertEquals(CodemossSettingsService.MAX_GEMINI_IDLE_REAP_MINUTES,
                settingsService.getGeminiIdleReapMinutes());

        settingsService.setGeminiIdleReapMinutes(45);
        assertEquals(45, settingsService.getGeminiIdleReapMinutes());
        JsonObject persisted = settingsService.readConfig().getAsJsonObject("gemini");
        assertEquals(45, persisted.get("idleReapMinutes").getAsInt());
    }

    @Test
    public void getterUsesTheDefaultForAHandEditedInvalidValue() throws Exception {
        JsonObject config = settingsService.readConfig();
        JsonObject gemini = new JsonObject();
        gemini.addProperty("idleReapMinutes", "abc");
        config.add("gemini", gemini);
        settingsService.writeConfig(config);

        assertEquals(CodemossSettingsService.DEFAULT_GEMINI_IDLE_REAP_MINUTES,
                settingsService.getGeminiIdleReapMinutes());
    }

    @Test
    public void getHandlerDispatchesTheCurrentValue() throws Exception {
        settingsService.setGeminiIdleReapMinutes(45);

        new GetGeminiIdleReapMinutesActionHandler().handle("", context);

        assertEquals(1, dispatched.size());
        assertEquals(DownstreamEvent.SETTING_GEMINI_IDLE_REAP_MINUTES.value(), dispatched.get(0)[0]);
        assertEquals(45, echoedMinutes(0));
    }

    @Test
    public void setHandlerEchoesTheClampedValue() throws Exception {
        SetGeminiIdleReapMinutesActionHandler handler = new SetGeminiIdleReapMinutesActionHandler();
        assertEquals(UpstreamAction.SET_GEMINI_IDLE_REAP_MINUTES, handler.action());

        handler.handle("{\"geminiIdleReapMinutes\":99}", context);
        assertEquals(DownstreamEvent.SETTING_GEMINI_IDLE_REAP_MINUTES.value(), dispatched.get(0)[0]);
        assertEquals(99, echoedMinutes(0));

        handler.handle("{\"geminiIdleReapMinutes\":2000}", context);
        assertEquals(CodemossSettingsService.MAX_GEMINI_IDLE_REAP_MINUTES, echoedMinutes(1));
        assertEquals(CodemossSettingsService.MAX_GEMINI_IDLE_REAP_MINUTES,
                settingsService.getGeminiIdleReapMinutes());
    }

    @Test
    public void setHandlerFallsBackToTheDefaultForANonNumericValue() throws Exception {
        // 仅接受 JSON 数字原始值(对齐权限对话框超时):字符串 "45" 不被当成 45。
        new SetGeminiIdleReapMinutesActionHandler()
                .handle("{\"geminiIdleReapMinutes\":\"45\"}", context);

        assertEquals(CodemossSettingsService.DEFAULT_GEMINI_IDLE_REAP_MINUTES, echoedMinutes(0));
        assertEquals(CodemossSettingsService.DEFAULT_GEMINI_IDLE_REAP_MINUTES,
                settingsService.getGeminiIdleReapMinutes());
    }

    @Test
    public void setHandlerToastsAndLeavesTheSettingAloneOnMalformedJson() throws Exception {
        settingsService.setGeminiIdleReapMinutes(45);

        new SetGeminiIdleReapMinutesActionHandler().handle("not json", context);

        assertEquals(DownstreamEvent.TOAST_ERROR.value(), dispatched.get(dispatched.size() - 1)[0]);
        assertEquals(45, settingsService.getGeminiIdleReapMinutes());
    }

    private int echoedMinutes(int dispatchIndex) {
        assertEquals(DownstreamEvent.SETTING_GEMINI_IDLE_REAP_MINUTES.value(), dispatched.get(dispatchIndex)[0]);
        return JsonParser.parseString(dispatched.get(dispatchIndex)[1])
                .getAsJsonObject()
                .get("geminiIdleReapMinutes")
                .getAsInt();
    }

    private static int clamp(double minutes) {
        return CodemossSettingsService.clampGeminiIdleReapMinutes(minutes);
    }
}
