package com.gkui.carwidgets;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/** Open-Meteo 当前天气请求，无 API key。多端点重试，一次取齐全部气象字段。 */
final class WeatherClient {

    static final class Weather {
        float temp;
        int code;
        int humidity;
        float feelsLike;
        float precipitation;
        int cloudCover;
        float pressureMsl;
        float pressureSurface;
        float windSpeed;
        int windDir;
        float windGust;
        float radiation;
        float radiationDirect;
        float radiationDiffuse;
        int isDay;
    }

    private static final String FIELDS =
            "temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,"
            + "weather_code,cloud_cover,pressure_msl,surface_pressure,"
            + "wind_speed_10m,wind_direction_10m,wind_gusts_10m,"
            + "shortwave_radiation,direct_normal_irradiance,diffuse_radiation,is_day";

    /**
     * 多端点重试：国内部分网络对 api.open-meteo.com 的 HTTPS 存在 DNS 污染/超时，
     * 而 HTTP 正常。按顺序尝试，任一成功即返回。
     * targetSdk=22 允许明文 HTTP，无需 NetworkSecurityConfig。
     */
    private static final String[] ENDPOINTS = new String[] {
            "http://api.open-meteo.com/v1/forecast",
            "https://api.open-meteo.com/v1/forecast",
            "http://api.open-meteo.com/v1/forecast",
    };

    static Weather fetch(double lat, double lon) throws Exception {
        return fetch(lat, lon, 4500, 4500);
    }

    /** 开机探测用短超时：数据未建立时快速失败，避免拖过探测间隔 */
    static Weather fetch(double lat, double lon, int connectMs, int readMs) throws Exception {
        String query = "?latitude=" + lat
                + "&longitude=" + lon
                + "&current=" + FIELDS
                + "&timezone=auto";
        Exception lastError = null;
        for (String base : ENDPOINTS) {
            try {
                return fetchOnce(base + query, connectMs, readMs);
            } catch (Exception e) {
                lastError = e;
            }
        }
        throw lastError != null ? lastError : new IOExceptionLite("no endpoint");
    }

    private static Weather fetchOnce(String url, int connectMs, int readMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestMethod("GET");
        conn.setDoInput(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOExceptionLite("HTTP " + code);
            InputStream in = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();

            JSONObject root = new JSONObject(sb.toString());
            JSONObject cur = root.getJSONObject("current");
            Weather w = new Weather();
            w.temp             = (float) cur.optDouble("temperature_2m", -999);
            w.code             = cur.optInt("weather_code", -1);
            w.humidity         = cur.optInt("relative_humidity_2m", -1);
            w.feelsLike        = (float) cur.optDouble("apparent_temperature", -999);
            w.precipitation    = (float) cur.optDouble("precipitation", -1);
            w.cloudCover       = cur.optInt("cloud_cover", -1);
            w.pressureMsl      = (float) cur.optDouble("pressure_msl", -1);
            w.pressureSurface  = (float) cur.optDouble("surface_pressure", -1);
            w.windSpeed        = (float) cur.optDouble("wind_speed_10m", -1);
            w.windDir          = cur.optInt("wind_direction_10m", -1);
            w.windGust         = (float) cur.optDouble("wind_gusts_10m", -1);
            w.radiation        = (float) cur.optDouble("shortwave_radiation", -1);
            w.radiationDirect  = (float) cur.optDouble("direct_normal_irradiance", -1);
            w.radiationDiffuse = (float) cur.optDouble("diffuse_radiation", -1);
            w.isDay            = cur.optInt("is_day", -1);
            return w;
        } finally {
            conn.disconnect();
        }
    }

    static class IOExceptionLite extends Exception {
        IOExceptionLite(String msg) { super(msg); }
    }
}
