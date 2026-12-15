package com.gkui.carwidgets;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

/** 手动指定天气位置：常用城市内置坐标，或输入经纬度；结果写 Prefs 并立即刷新卡片。 */
public class SettingsActivity extends Activity implements View.OnClickListener {

    private static final String[][] CITIES = {
            {"西城", "39.915", "116.360", "北京市西城区"},
            {"厦门", "24.480", "118.089", "厦门市"},
            {"福州", "26.074", "119.296", "福州市"},
            {"泉州", "24.874", "118.676", "泉州市"},
            {"广州", "23.130", "113.264", "广州市"},
            {"上海", "31.230", "121.474", "上海市"},
            {"北京", "39.905", "116.397", "北京市"},
            {"深圳", "22.543", "114.058", "深圳市"},
            {"杭州", "30.274", "120.155", "杭州市"},
            {"成都", "30.573", "104.067", "成都市"},
            {"武汉", "30.593", "114.306", "武汉市"},
            {"西安", "34.341", "108.940", "西安市"}
    };

    private final int[] CITY_BTNS = {
            R.id.btn_xicheng, R.id.btn_xiamen, R.id.btn_fuzhou, R.id.btn_quanzhou,
            R.id.btn_guangzhou, R.id.btn_shanghai, R.id.btn_beijing, R.id.btn_shenzhen,
            R.id.btn_hangzhou, R.id.btn_chengdu, R.id.btn_wuhan, R.id.btn_xian
    };

    private TextView tvCurrent;
    private EditText etLat;
    private EditText etLon;
    private EditText etMinTime;
    private EditText etMinDist;
    private EditText etMaxRefresh;
    private EditText etProbeWait;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        tvCurrent = (TextView) findViewById(R.id.tv_current);
        etLat = (EditText) findViewById(R.id.et_lat);
        etLon = (EditText) findViewById(R.id.et_lon);
        etMinTime = (EditText) findViewById(R.id.et_min_time);
        etMinDist = (EditText) findViewById(R.id.et_min_dist);
        etMaxRefresh = (EditText) findViewById(R.id.et_max_refresh);
        etProbeWait = (EditText) findViewById(R.id.et_probe_wait);

        for (int id : CITY_BTNS) findViewById(id).setOnClickListener(this);
        findViewById(R.id.btn_save_coord).setOnClickListener(this);
        findViewById(R.id.btn_auto).setOnClickListener(this);
        findViewById(R.id.btn_save_rules).setOnClickListener(this);
        findViewById(R.id.btn_close).setOnClickListener(this);

        refreshCurrent();
        fillCoordInputs();
        fillRuleInputs();
    }

    /** 刷新规则输入框带出当前值（未设置过则用默认值） */
    private void fillRuleInputs() {
        etMinTime.setText(String.valueOf(Prefs.getInt(this, Prefs.K_MIN_TIME_MIN, Prefs.DEF_MIN_TIME_MIN)));
        etMinDist.setText(String.valueOf(Prefs.getFloat(this, Prefs.K_MIN_DIST_KM, Prefs.DEF_MIN_DIST_KM)));
        etMaxRefresh.setText(String.valueOf(Prefs.getInt(this, Prefs.K_MAX_REFRESH_MIN, Prefs.DEF_MAX_REFRESH_MIN)));
        etProbeWait.setText(String.valueOf(Prefs.getInt(this, Prefs.K_PROBE_WAIT_SEC, Prefs.DEF_PROBE_WAIT_SEC)));
    }

    /** 输入框默认带出当前记录的经纬度：手动值优先，否则用最后一次定位值 */
    private void fillCoordInputs() {
        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        String la = Prefs.getString(this,
                manual ? Prefs.K_MANUAL_LAT_S : Prefs.K_LAT + "_s", "");
        String lo = Prefs.getString(this,
                manual ? Prefs.K_MANUAL_LON_S : Prefs.K_LON + "_s", "");
        if (!TextUtils.isEmpty(la)) etLat.setText(la);
        if (!TextUtils.isEmpty(lo)) etLon.setText(lo);
    }

    private void refreshCurrent() {
        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        String city = Prefs.getString(this, Prefs.K_CITY, "");
        if (manual) {
            String la = Prefs.getString(this, Prefs.K_MANUAL_LAT_S, "");
            String lo = Prefs.getString(this, Prefs.K_MANUAL_LON_S, "");
            tvCurrent.setText("当前：手动指定 " + city + "（" + la + ", " + lo + "）");
        } else {
            tvCurrent.setText("当前：自动定位 " + (TextUtils.isEmpty(city) ? "尚未获取" : city));
        }
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.btn_auto) {
            Prefs.put(this, Prefs.K_MANUAL_MODE, false);
            // 关键：清掉手动坐标与城市名，否则 UpdateService 的 needResolve 判定为无需重算，
            // 旧坐标/坐标字符串会被一直沿用，看起来"无法恢复自动定位"
            Prefs.put(this, Prefs.K_CITY, "");
            Prefs.put(this, Prefs.K_LAT + "_s", "");
            Prefs.put(this, Prefs.K_LON + "_s", "");
            refreshCurrent();
            Toast.makeText(this, "已恢复自动定位，正在刷新", Toast.LENGTH_SHORT).show();
            triggerUpdate();
            return;
        }
        if (id == R.id.btn_save_rules) {
            saveRules();
            return;
        }
        if (id == R.id.btn_close) {
            finish();
            return;
        }
        if (id == R.id.btn_save_coord) {
            String la = etLat.getText().toString().trim();
            String lo = etLon.getText().toString().trim();
            double lat, lon;
            try {
                lat = Double.parseDouble(la);
                lon = Double.parseDouble(lo);
            } catch (Exception e) {
                Toast.makeText(this, "经纬度格式不正确", Toast.LENGTH_SHORT).show();
                return;
            }
            if (lat < -90 || lat > 90 || lon < -180 || lon > 180) {
                Toast.makeText(this, "经纬度超出范围", Toast.LENGTH_SHORT).show();
                return;
            }
            // 坐标不直接当城市名显示，交给 UpdateService 按经纬度反查真实区级地名
            save(lat, lon, "");
            return;
        }
        for (int i = 0; i < CITY_BTNS.length; i++) {
            if (id == CITY_BTNS[i]) {
                String[] city = CITIES[i];
                save(Double.parseDouble(city[1]), Double.parseDouble(city[2]), city[3]);
                return;
            }
        }
    }

    /** 保存刷新规则，超范围夹到边界；重排闹钟让新间隔立即生效 */
    private void saveRules() {
        int minTime, maxRefresh, probeWait;
        float minDist;
        try {
            minTime = Integer.parseInt(etMinTime.getText().toString().trim());
            minDist = Float.parseFloat(etMinDist.getText().toString().trim());
            maxRefresh = Integer.parseInt(etMaxRefresh.getText().toString().trim());
            probeWait = Integer.parseInt(etProbeWait.getText().toString().trim());
        } catch (Exception e) {
            Toast.makeText(this, "请输入有效数字", Toast.LENGTH_SHORT).show();
            return;
        }
        int mt = clamp(minTime, Prefs.RANGE_MIN_TIME_LO, Prefs.RANGE_MIN_TIME_HI);
        float md = clamp(minDist, Prefs.RANGE_MIN_DIST_LO, Prefs.RANGE_MIN_DIST_HI);
        int mr = clamp(maxRefresh, Prefs.RANGE_MAX_REFRESH_LO, Prefs.RANGE_MAX_REFRESH_HI);
        int pw = clamp(probeWait, Prefs.RANGE_PROBE_WAIT_LO, Prefs.RANGE_PROBE_WAIT_HI);
        Prefs.put(this, Prefs.K_MIN_TIME_MIN, mt);
        Prefs.put(this, Prefs.K_MIN_DIST_KM, md);
        Prefs.put(this, Prefs.K_MAX_REFRESH_MIN, mr);
        Prefs.put(this, Prefs.K_PROBE_WAIT_SEC, pw);
        // 闸门时钟归零，让新规则在下一次检查就能完整生效
        Prefs.put(this, Prefs.K_LAST_REFRESH, -1L);
        UpdateService.scheduleNext(this, UpdateService.minTimeMs(this));
        fillRuleInputs();
        Toast.makeText(this, "已保存：间隔" + mt + "分 / 位移" + md + "公里 / 增量" + mr + "分 / 开机等待" + pw + "秒",
                Toast.LENGTH_SHORT).show();
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private void save(double lat, double lon, String label) {
        Prefs.put(this, Prefs.K_MANUAL_MODE, true);
        Prefs.put(this, Prefs.K_MANUAL_LAT_S, String.valueOf(lat));
        Prefs.put(this, Prefs.K_MANUAL_LON_S, String.valueOf(lon));
        Prefs.put(this, Prefs.K_MANUAL_CITY, label);
        Prefs.put(this, Prefs.K_CITY, label);
        refreshCurrent();
        Toast.makeText(this, "已设置 " + label + "，正在刷新天气", Toast.LENGTH_SHORT).show();
        triggerUpdate();
    }

    private void triggerUpdate() {
        Intent i = new Intent(this, UpdateService.class).setAction(UpdateService.ACTION_FORCE);
        startService(i);
        WidgetRenderer.refreshAll(this);
        finish();
    }
}
