package com.gkui.carwidgets;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 定位：优先主动请求一次系统定位（车机 last known 常为空），带时效的 last known 兜底，
 * 最后才用 IP 反查（仅粗略，车机 4G 出口 IP 常与真实位置不符）。
 * 天气始终按经纬度请求，城市名仅作显示标签。
 */
final class Locator {

    static final class Fix {
        double lat;
        double lon;
        long time;
        String city;
        boolean approximate;
    }

    /** 主动定位：新缓存 -> 请求一次 -> 旧缓存 -> IP 兜底 */
    static Fix current(Context c) {
        return current(c, 6000L);
    }

    /** 开机探测用更短的主动定位等待，避免拖过探测间隔 */
    static Fix current(Context c, long requestTimeoutMs) {
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return fromIp();

        // 1) 5 分钟内的 last known 直接用（其他 app 刚定位过）
        Location recent = bestKnown(lm, 5 * 60 * 1000L);
        if (recent != null) return toFix(recent, false);

        // 2) 主动请求一次系统定位（network + gps）
        Location fresh = requestOnce(lm, requestTimeoutMs);
        if (fresh != null) return toFix(fresh, false);

        // 3) 旧 last known 也比 IP 出口位置准
        Location stale = bestKnown(lm, Long.MAX_VALUE);
        if (stale != null) return toFix(stale, false);

        // 4) 最后才 IP 兜底（车机 4G 出口 IP 常在北京，仅粗略）
        return fromIp();
    }

    private static Fix toFix(Location l, boolean approximate) {
        Fix f = new Fix();
        f.lat = l.getLatitude();
        f.lon = l.getLongitude();
        f.time = l.getTime();
        f.approximate = approximate;
        return f;
    }

    /** 取时效内最新的 last known */
    private static Location bestKnown(LocationManager lm, long maxAgeMs) {
        long now = System.currentTimeMillis();
        Location best = null;
        String[] providers = new String[] {
                LocationManager.PASSIVE_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER
        };
        for (String p : providers) {
            Location l = safeGet(lm, p);
            if (l != null && now - l.getTime() <= maxAgeMs
                    && (best == null || l.getTime() > best.getTime())) {
                best = l;
            }
        }
        return best;
    }

    private static Location safeGet(LocationManager lm, String provider) {
        try {
            return lm.getLastKnownLocation(provider);
        } catch (Exception e) {
            return null;
        }
    }

    /** 在带 Looper 的线程上请求一次定位，拿到首个 fix 即返回 */
    private static Location requestOnce(LocationManager lm, long timeoutMs) {
        HandlerThread ht = new HandlerThread("carwidgets-loc");
        ht.start();
        Looper looper = ht.getLooper();
        final Location[] result = new Location[1];
        final CountDownLatch latch = new CountDownLatch(1);
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location l) {
                result[0] = l;
                latch.countDown();
            }
            @Override public void onStatusChanged(String p, int s, Bundle e) {}
            @Override public void onProviderEnabled(String p) {}
            @Override public void onProviderDisabled(String p) {}
        };
        boolean requested = false;
        try {
            String[] providers = new String[] {
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.GPS_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER
            };
            for (String p : providers) {
                try {
                    if (lm.isProviderEnabled(p)) {
                        lm.requestLocationUpdates(p, 0, 0, listener, looper);
                        requested = true;
                    }
                } catch (Exception ignored) {
                }
            }
            if (requested) latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            return result[0];
        } catch (InterruptedException e) {
            return result[0];
        } finally {
            try { lm.removeUpdates(listener); } catch (Exception ignored) {}
            ht.quit();
        }
    }

    /** 无经纬度缓存时，用 IP 反查获取粗略经纬度 */
    private static Fix fromIp() {
        IpResult ip = queryIp();
        if (ip == null) return null;
        Fix f = new Fix();
        f.lat = ip.lat;
        f.lon = ip.lon;
        f.city = ip.city;
        f.time = System.currentTimeMillis();
        f.approximate = true;
        return f;
    }

    /** 基于经纬度反查中文地名（免 key，精确 to 区县），优先于 Geocoder/IP */
    static String placeName(double lat, double lon) {
        return placeName(lat, lon, 4500);
    }

    /** 开机探测用短超时 */
    static String placeName(double lat, double lon, int timeoutMs) {
        // HTTPS 在国内车机常被 DNS 污染导致超时；HTTP 实测稳定，故 HTTP 优先、HTTPS 兜底
        String[] schemes = {"http", "https"};
        for (String scheme : schemes) {
            String name = placeNameOnce(scheme, lat, lon, timeoutMs);
            if (name != null && name.length() > 0) return name;
        }
        return null;
    }

    private static String placeNameOnce(String scheme, double lat, double lon, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            String url = scheme + "://api.bigdatacloud.net/data/reverse-geocode-client"
                    + "?latitude=" + lat + "&longitude=" + lon + "&localityLanguage=zh-CN";
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONObject o = new JSONObject(sb.toString());
            String city = norm(o.optString("city", ""));
            String district = norm(o.optString("locality", ""));
            if (district.length() == 0) district = norm(o.optString("principalSubdivision", ""));
            if (district.length() > 0 && city.length() > 0 && !district.equals(city)) {
                return city + " · " + district;
            }
            if (city.length() > 0) return city;
            return district.length() > 0 ? district : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 繁简映射：OpenCC 字库的 3510 个 BMP 单字映射（覆盖全部中国地名用字） */
    private static final String TRAD =
                "「」『』㑯㑳㑶㒺㓂㓨㕁㕑㕘㕥㘚㘭㜄㜏㝛㝠㠀㠏㠯㠶㡌㢘㤙㥦㥮㨗㨪㨿㩗㩜㩦㩳㩵㪚㪟㬉"
+                "㬪㯭㱃㳒㴱㼝㽞㿜䁻䃮䈰䊀䊷䋙䋚䋹䋻䍦䎱䗬䘏䘑䘚䙡䛐䛡䜀䝔䝼䠀䠶䥇䥑䥥䥱䦛䦟䬃䭾䯀"
+                "䰟䰾䱷䱽䲁䲘䳘䴉䶊丟丣並乗乹乾亁亂亙亝亞亱亷亾佇佈佔併來侖侶侷俁係俔俠俥俬俻倀倆"
+                "倈倉個倐們倖倣倫倲倸偉偑側偵偽傌傑傖傘備傚傢傭傯傳傴債傷傾僂僅僉僊働僑僕僞僥僨僱"
+                "價儀儁儂億儈儉儌儎儐儔儕儘償優儲儷儸儺儻儼兇兌兎兒兗兠內兩冄冊冐冑冪冺凈凍凜凢凱"
+                "凴別刦刧刪刼剄則剉剋剎剏剗剙剛剝剮剳剴創剷剹劃劄劇劉劊劌劍劏劑劒劚効勁勅勌動務勛"
+                "勝勞勢勦勩勱勳勵勸勻匟匭匯匱匲匳區協卹卻卽厀厙厠厤厭厰厲厴參叄叢吒吚吳吶呂呌呪咊"
+                "咼員哶唄唕唘唚唸啎問啑啓啗啞啟啢啣喎喚喪喫喬單喲嗁嗆嗇嗊嗎嗚嗩嗶嘆嘍嘑嘓嘔嘖嘗嘜"
+                "嘠嘩嘮嘯嘰嘵嘷嘸嘽噁噉噓噚噝噠噥噦噯噲噴噸噹嚀嚇嚌嚐嚕嚙嚥嚦嚨嚮嚲嚳嚴嚶囀囁囂囅"
+                "囈囉囌囑囓囙囪圅圇國圍園圓圖團坿垜垻埡埰執堅堊堖堝堯報場塊塋塏塒塗塚塟塢塤塲塵塹"
+                "墊墖墜墮墰墳墶墻墾壇壋壎壓壘壙壚壜壞壟壠壢壩壪壯壺壻壼壽夘夠夢夥夾奐奧奩奪奬奮奼"
+                "妝妬妳妷姉姍姙姦姪姸娛婁婣婦婬婭媍媧媯媰媼媽媿嫋嫗嫰嫵嫺嫻嫿嬀嬃嬈嬋嬌嬙嬝嬡嬤嬪"
+                "嬭嬰嬸嬾孃孋孌孫學孼孿宂宮寀寃寑寢實寧審寫寬寳寵寶尅將專尋對導尒尙尟尠尷屆屍屓屛"
+                "屜屢層屨屬屭岅岡峝峯峴島峽崍崑崗崙崢崬嵐嵗嵾嶁嶃嶄嶇嶔嶗嶠嶢嶧嶨嶮嶸嶺嶼嶽巋巒巔"
+                "巖巰巵巹帀帋帥師帬帳帶幀幃幇幑幓幗幘幙幚幟幣幫幬幹幾庫庻庽廁廂廄廈廎廐廕廚廝廟廠"
+                "廡廢廣廩廬廳廵廹廻弒弔弳張強彆彈彌彎彔彙彞彠彥彫彲彿徃後徑從徠徧復徵徹怱怳恆恠恡"
+                "恥悅悞悤悵悶悽惏惡惥惱惲惷惻愛愜愨愴愷愽愾慄態慍慘慙慚慟慣慤慪慫慮慳慴慶慺慼慽慾"
+                "憂憇憊憍憐憑憒憖憚憤憫憮憲憶懇應懌懍懞懟懣懤懧懨懲懶懷懸懺懼懾戀戇戔戞戧戩戰戱戲"
+                "戶戹扞抝拋拚挩挱挵挾捄捨捫捱捲掃掄掆掗掙掛採掽揀揑揚換揫揮揯揷揹搆搇搉損搖搗搤搥"
+                "搨搯搵搶搾摃摑摜摟摯摳摶摺摻撈撏撐撓撝撟撡撣撥撦撫撲撳撻撾撿擁擄擇擊擋擓擔擕據擠"
+                "擣擥擧擬擯擰擱擲擴擷擺擻擼擽擾攄攆攏攔攖攙攛攜攝攢攣攤攩攪攬攷敂敍敎敓敗敘敵數敺"
+                "斂斃斆斕斬斷於旂旣旤旹旾昇昬時晉晝暈暉暘暢暫暱曄曆曇曉曏曖曠曡曨曬書會朞朢朧朮朶"
+                "東杴枱枴柵柺査栁栞栢栰桒桮桺桿梔梘條梟梲棄棊棖棗棟棡棧棲棶椏椗椲椶椷椾楊楓楥楨業"
+                "極榘榦榪榮榲榿構槍槓槕槤槧槨槮槳槶槼樁樂樅樑樓標樞樢樣樧樫樳樸樹樺樿橈橋橜機橢橫"
+                "檁檉檔檜檟檢檣檮檯檳檸檻櫃櫈櫓櫚櫛櫝櫞櫟櫥櫧櫨櫪櫫櫬櫱櫳櫸櫻欄欅權欏欒欖欝欞欵欽"
+                "歎歐歛歟歡歲歴歷歸歿殀殘殞殤殨殫殭殮殯殰殲殺殻殼毀毆毧毬毿氂氈氊氌氣氫氬氳氷氾汎"
+                "汙汚決沒沖況泝洩洶浹涇涖涗涼淒淚淛淥淨淩淪淵淶淺渖渙減渢渦測渾湊湞湧湯湼溈準溝溫"
+                "溮溳溼滄滅滌滎滙滛滬滯滲滷滸滻滾滿漁漊漚漢漣漬漲漵漸漿潁潄潑潔潙潚潛潤潯潰潷潿澀"
+                "澁澆澇澐澗澠澤澦澩澮澱澾濁濃濄濇濕濘濚濛濜濟濤濧濫濰濱濶濺濼濾瀂瀅瀆瀇瀉瀋瀏瀕瀘"
+                "瀝瀟瀠瀦瀧瀨瀰瀲瀾灃灄灋灑灕灘灝灠灡灣灤灧灩災為烏烖烴無煉煑煒煗煙煢煥煩煬煱熅熈"
+                "熒熗熱熲熾燁燄燈燉燒燙燜營燦燬燭燴燶燻燼燾爍爐爗爛爭爲爺爾牀牆牋牎牐牓牕牘牠牴牽"
+                "犖犛犢犧狀狥狹狽猂猙猨猶猻獁獃獄獅獎獘獧獨獪獫獮獰獱獲獵獷獸獺獻獼玀玅現琖琱琺琿"
+                "瑇瑋瑒瑣瑤瑩瑪瑯瑲璉璡璢璣璦璫璯環璵璸璽璿瓊瓏瓔瓚甌甎甕甖甞產産甦甯畂畆畝畢畧畫"
+                "畮異畱畵當疇疊疎疘疿痐痙痠痲痺痾瘂瘉瘋瘍瘓瘖瘞瘡瘧瘮瘲瘺瘻療癄癅癆癇癈癉癒癘癟癡"
+                "癢癤癥癧癩癬癭癮癰癱癲發皁皐皚皜皰皷皸皺盃盇盌盜盞盡監盤盧盪眎眞眡眥眾睏睜睞睠睪"
+                "瞇瞖瞘瞜瞞瞭瞶瞼矁矇矓矙矚矯砲硃硜硤硨硯碕碩碪碭碸確碼碽磑磚磟磠磣磧磯磽磾礄礆礎"
+                "礙礦礪礫礬礱祕祘祿禍禎禕禡禦禪禮禰禱禿秈秊秌秖稅稈稉稏稜稟稬稭種稱稾穀穇穌積穎穠"
+                "穡穢穤穨穩穫穭穽窓窩窪窮窯窰窵窶窺窻竄竅竇竈竊竝竢竪競筆筍筞筧筩筯筴箇箋箏箒箠節"
+                "範築篋篔篛篠篤篩篳簀簍簑簒簞簡簣簫簮簷簹簽簾籃籌籐籔籙籛籜籟籠籤籩籪籬籮籲粃粧粵"
+                "糉糝糞糧糰糲糴糶糹糾紀紂約紅紆紇紈紉紋納紐紓純紕紖紗紘紙級紛紜紝紡紥紬紮細紱紲紳"
+                "紵紹紺紼紿絀終絃組絅絆絎絏結絕絛絝絞絡絢給絨絰統絲絳絶絹綁綃綆綈綉綌綏綐綑經綜綞"
+                "綠綢綣綫綬維綯綰綱網綳綴綵綸綹綺綻綽綾綿緄緇緊緋緐緑緒緓緔緗緘緙線緜緝緞締緡緣緥"
+                "緦編緩緬緯緱緲練緶緹緻緼縈縉縊縋縐縑縕縗縛縝縞縟縣縧縫縭縮縱縲縳縴縵縶縷縹總績繃"
+                "繅繆繒織繕繖繙繚繞繡繢繦繩繪繫繭繮繯繰繳繸繹繼繽繾繿纇纈纊續纍纏纓纔纖纘纜缐缽罃"
+                "罇罈罋罌罎罰罵罷罸羅羆羈羋羗羢羣羥羨義羶翄習翫翬翶翹翽耡耬耮聖聞聯聰聲聳聵聶職聹"
+                "聽聾肅肎肐肧胷脃脅脇脈脗脛脣脩脫脹腁腎腖腡腦腫腳腸膃膓膕膚膞膠膩膽膾膿臈臉臋臍臏"
+                "臕臘臙臚臝臟臠臢臥臨臯臺與興舉舊舖舘舩艙艢艤艦艪艫艱艷芲芻茘茲荊荳莊莖莢莧華菴菸"
+                "萇萊萬萲萴萵葉葒葠葤葦葯葷蒐蒓蒔蒕蒞蒼蓀蓆蓋蓡蓮蓯蓴蓽蔔蔕蔘蔞蔣蔥蔦蔭蕁蕆蕎蕒蕓"
+                "蕕蕘蕚蕢蕩蕪蕭蕷蕿薀薈薊薌薑薔薘薟薦薩薳薴薵薹薺藍藎藝藥藪藭藴藶藹藺藼蘀蘄蘆蘇蘊"
+                "蘋蘐蘓蘚蘞蘢蘤蘭蘺蘿虆處虛虜號虧虯蚘蛕蛺蛻蜆蜋蜖蜨蝕蝟蝦蝨蝯蝱蝸螄螎螞螡螢螮螻螿"
+                "蟁蟄蟇蟈蟎蟣蟬蟯蟲蟶蟻蠁蠅蠆蠍蠏蠐蠑蠒蠔蠟蠣蠨蠭蠱蠶蠻衂衆衇衊術衕衚衛衝衞衺袞袟"
+                "袵裊裌裏補裝裠裡製複褌褘褭褲褳褸褻襃襇襉襍襏襖襝襠襤襪襬襯襲襴覇覈覊見覎規覓覔視"
+                "覘覡覥覦覩親覬覯覲覷覺覽覿觀觝觴觶觸訁訂訃計訊訌討訐訒訓訕訖託記訛訝訟訢訣訥訩訪"
+                "設許訴訶診註証詁詆詎詐詒詔評詖詗詘詛詞詠詡詢詣試詩詫詬詭詮詰話該詳詵詶詼詿誄誅誆"
+                "誇誌認誑誒誕誖誘誚語誠誡誣誤誥誦誨說説誰課誶誹誼誾調諂諄談諉請諍諏諑諒論諗諛諜諝"
+                "諞諡諢諤諦諧諫諭諮諱諳諶諷諸諺諼諾謀謁謂謄謅謊謌謎謐謔謖謗謙謚講謝謠謡謨謫謬謭謳"
+                "謹謾譁證譌譎譏譔譖識譙譚譜譟譫譭譯議譴護譸譼譽譾讀讁讅變讋讌讎讐讒讓讕讖讚讜讞讬"
+                "谘豈豎豐豓豔豬豶貍貓貙貛貝貞貟負財貢貧貨販貪貫責貯貰貲貳貴貶買貸貺費貼貽貿賀賁賂"
+                "賃賄賅資賈賉賊賑賒賓賕賙賚賛賜賞賠賡賢賣賤賦賧質賫賬賭賰賴賵賷賺賻購賽賾贄贅贇贈"
+                "贊贋贍贏贐贓贔贖贗贛贜赬趂趕趙趨趲跡跥踁踐踫踰踴蹌蹏蹕蹟蹠蹣蹤蹧蹵蹺躂躉躊躋躍躎"
+                "躑躒躓躕躚躡躥躦躪躭躳躶軀車軋軌軍軑軒軔軛軟軤軫軲軸軹軺軻軼軾較輅輇輈載輊輒輓輔"
+                "輕輙輛輜輝輞輟輥輦輩輪輬輭輯輳輸輻輼輾輿轀轂轄轅轆轉轍轎轔轟轡轢轤辠辢辤辦辭辮辯"
+                "農辳迴迻逈逕這連逥逩逬週進遉遊運過達違遙遜遞遠遡適遯遲遶遷選遺遼邁還邇邊邏邐郟郵"
+                "鄆鄉鄒鄔鄖鄧鄭鄰鄲鄴鄶鄺酇酈酖酧醃醆醕醖醜醞醟醣醫醬醯醱醻醼釀釁釃釅釋釐釒釓釔釕"
+                "釗釘釙針釣釤釦釧釩釬釵釷釹釺釾鈀鈁鈃鈄鈅鈈鈉鈍鈎鈐鈑鈒鈔鈕鈞鈡鈣鈥鈦鈧鈮鈰鈳鈴鈷"
+                "鈸鈹鈺鈽鈾鈿鉀鉄鉅鉆鉈鉉鉋鉍鉑鉕鉗鉚鉛鉞鉢鉤鉦鉨鉬鉭鉳鉶鉸鉺鉻鉿銀銃銅銍銑銓銖銘"
+                "銚銛銜銠銣銥銦銨銩銪銫銬銱銲銳銷銹銻銼鋁鋃鋅鋇鋌鋏鋒鋙鋝鋟鋣鋤鋥鋦鋨鋩鋪鋭鋮鋯鋰"
+                "鋱鋶鋸鋼錁錄錆錇錈錏錐錒錕錘錙錚錛錟錠錡錢錦錨錩錫錮錯録錳錶錸錼鍀鍁鍃鍅鍆鍇鍈鍊"
+                "鍋鍍鍔鍘鍚鍛鍠鍤鍥鍩鍫鍬鍰鍳鍵鍶鍺鍼鍾鎂鎄鎇鎊鎌鎔鎖鎗鎘鎚鎛鎡鎢鎣鎦鎧鎩鎪鎬鎭鎮"
+                "鎰鎲鎳鎵鎶鎸鎻鎿鏃鏇鏈鏌鏍鏐鏑鏗鏘鏜鏝鏞鏟鏡鏢鏤鏨鏰鏵鏷鏹鏺鏽鐃鐋鐐鐒鐓鐔鐘鐙鐝"
+                "鐠鐥鐦鐧鐨鐫鐮鐯鐲鐳鐵鐶鐸鐺鐿鑄鑈鑊鑌鑑鑒鑔鑕鑚鑛鑞鑠鑣鑤鑥鑭鑰鑱鑲鑵鑷鑹鑼鑽鑾"
+                "鑿钁钂钜锺镟長門閂閃閆閈閉開閌閎閏閑閒間閔閘閙閡閣閤閥閧閨閩閫閬閭閱閲閶閹閻閼閽"
+                "閾閿闃闆闇闈闊闋闌闍闐闒闓闔闕闖闚關闞闠闡闢闤闥阨阬陗陘陜陝陞陣陰陳陸陻陽陿隂隄"
+                "隉隊階隕隖際隣隨險隯隱隴隷隸隻雋雖雙雛雜雞離難雲電霑霢霧霽靂靄靆靈靉靚靜靝靦靨靭"
+                "靱鞀鞏鞝鞦鞵鞽韁韃韆韈韉韋韌韍韓韙韜韝韞韤韮韻響頁頂頃項順頇須頊頌頎頏預頑頒頓頗"
+                "領頜頟頡頤頦頭頮頰頲頴頷頸頹頻頼頽顆顇顋題額顎顏顒顓顔願顙顛類顢顥顦顧顫顬顯顰顱"
+                "顳顴風颭颮颯颱颳颶颸颺颻颼飀飃飄飆飈飛飜飠飢飣飤飥飩飪飫飭飯飱飲飴飼飽飾飿餁餃餄"
+                "餅餈餉養餌餎餏餑餒餓餕餖餘餚餛餜餞餡館餬餱餳餵餶餷餹餺餻餼餽餾餿饁饃饅饈饉饊饋饌"
+                "饍饑饒饗饜饝饞饢馀馬馭馮馱馳馴馹駁駈駐駑駒駔駕駘駙駛駝駟駡駢駭駰駱駸駿騁騂騅騌騍"
+                "騎騏騐騖騙騣騤騧騫騭騮騰騶騷騸騾驀驁驂驃驄驅驊驌驍驏驕驗驘驚驛驟驢驤驥驦驪驫骯骽"
+                "骾髈髏髒體髕髖髥髮鬀鬆鬉鬍鬚鬢鬥鬦鬧鬨鬩鬪鬮鬰鬱鬹魎魘魚魛魢魨魯魴魷魺鮁鮃鮊鮋鮍"
+                "鮎鮐鮑鮒鮓鮚鮜鮝鮞鮣鮦鮪鮫鮭鮮鮳鮶鮺鯀鯁鯇鯉鯊鯒鯔鯕鯖鯗鯛鯝鯡鯢鯤鯧鯨鯪鯫鯰鯴鯷"
+                "鯽鯿鰁鰂鰃鰆鰈鰉鰌鰍鰏鰐鰒鰓鰛鰜鰟鰠鰣鰥鰧鰨鰩鰭鰮鰱鰲鰳鰵鰷鰹鰺鰻鰼鰾鱂鱅鱈鱉鱒"
+                "鱔鱖鱗鱘鱝鱟鱠鱣鱤鱧鱨鱭鱯鱷鱸鱺鳥鳧鳩鳬鳲鳳鳴鳶鳾鴆鴇鴈鴉鴒鴕鴛鴝鴞鴟鴣鴦鴨鴯鴰"
+                "鴴鴷鴻鴿鵁鵂鵃鵐鵑鵒鵓鵜鵝鵞鵠鵡鵪鵬鵮鵯鵰鵲鵶鵷鵾鶄鶇鶉鶊鶓鶖鶘鶚鶡鶥鶩鶪鶬鶯鶲"
+                "鶴鶹鶺鶻鶼鶿鷀鷁鷂鷄鷈鷉鷊鷓鷖鷗鷙鷚鷥鷦鷫鷯鷰鷲鷳鷴鷸鷹鷺鷽鸂鸇鸊鸌鸎鸏鸕鸘鸚鸛"
+                "鸝鸞鹵鹹鹺鹻鹼鹽麗麥麩麪麫麯麴麵麹麺麼麽黃黌點黨黲黴黶黷黽黿鼂鼃鼇鼈鼉鼕鼴齊齋齎"
+                "齏齒齔齕齗齙齜齟齠齡齣齦齧齪齬齲齶齷龍龎龐龑龔龕龜鿁鿐鿓｢｣";
    private static final String SIMP =
                "“”‘’㑔㑇㐹罔寇刾却厨参以㘎坳㚯㛣宿冥岛㟆以帆帽廉恩惬㤘捷晃据携㨫携㧐擜散敦暖"
+                "叠橹饮法深碗留瘪䀥鿎筲糊䌶䌺䌻䌿䌾䍠䎬蜂恤脉卒䙌词话䜧獾䞍蹚射䦂鿏镰䥾䦶䦷飒驮䯅"
+                "魂鲃䲣䲝鳚鳤鹅鹮衄丢卯并乘干干干乱亘斋亚夜廉亡伫布占并来仑侣局俣系伣侠伡私备伥俩"
+                "俫仓个倏们幸仿伦㑈睬伟㐽侧侦伪㐷杰伧伞备效家佣偬传伛债伤倾偻仅佥仙动侨仆伪侥偾雇"
+                "价仪俊侬亿侩俭侥傤傧俦侪尽偿优储俪㑩傩傥俨凶兑兔儿兖兜内两冉册冒胄幂泯净冻凛凡凯"
+                "凭别劫劫删劫刭则锉克刹创刬创刚剥剐札剀创铲戮划札剧刘刽刿剑㓥剂剑㔉效劲敕倦动务勋"
+                "胜劳势剿勚劢勋励劝匀炕匦汇匮奁奁区协恤却即膝厍厕历厌厂厉厣参叁丛咤咿吴呐吕叫咒和"
+                "呙员咩呗唣启吣念忤问喋启啖哑启唡衔㖞唤丧吃乔单哟啼呛啬唝吗呜唢哔叹喽呼啯呕啧尝唛"
+                "嘎哗唠啸叽哓嗥呒啴恶啖嘘㖊咝哒哝哕嗳哙喷吨当咛吓哜尝噜啮咽呖咙向亸喾严嘤啭嗫嚣冁"
+                "呓啰苏嘱啮因囱函囵国围园圆图团附垛坝垭采执坚垩垴埚尧报场块茔垲埘涂冢葬坞埙场尘堑"
+                "垫塔坠堕坛坟垯墙垦坛垱埙压垒圹垆坛坏垄垅坜坝塆壮壶婿壸寿卯够梦伙夹奂奥奁夺奖奋姹"
+                "妆妒你侄姊姗妊奸侄妍娱娄姻妇淫娅妇娲妫㛀媪妈愧袅妪嫩妩娴娴婳妫媭娆婵娇嫱袅嫒嬷嫔"
+                "奶婴婶懒娘㛤娈孙学孽孪冗宫采冤寝寝实宁审写宽宝宠宝克将专寻对导尔尚鲜鲜尴届尸屃屏"
+                "屉屡层屦属屃坂冈峒峰岘岛峡崃昆岗仑峥岽岚岁㟥嵝崭崭岖嵚崂峤峣峄峃崄嵘岭屿岳岿峦巅"
+                "岩巯卮卺匝纸帅师裙帐带帧帏帮徽㡎帼帻幕帮帜币帮帱干几库庶寓厕厢厩厦庼厩荫厨厮庙厂"
+                "庑废广廪庐厅巡迫回弑吊弪张强别弹弥弯录汇彝彟彦雕彨佛往后径从徕遍复征彻匆恍恒怪吝"
+                "耻悦悮匆怅闷凄婪恶恿恼恽蠢恻爱惬悫怆恺博忾栗态愠惨惭惭恸惯悫怄怂虑悭慑庆㥪戚戚欲"
+                "忧憩惫㤭怜凭愦慭惮愤悯怃宪忆恳应怿懔蒙怼懑㤽㤖恹惩懒怀悬忏惧慑恋戆戋戛戗戬战戯戏"
+                "户厄捍拗抛拼捝挲弄挟救舍扪挨卷扫抡㧏挜挣挂采碰拣捏扬换揪挥搄插背构揿榷损摇捣扼捶"
+                "拓掏揾抢榨扛掴掼搂挚抠抟折掺捞挦撑挠㧑挢操掸拨扯抚扑揿挞挝捡拥掳择击挡㧟担携据挤"
+                "捣㧛举拟摈拧搁掷扩撷摆擞撸㧰扰摅撵拢拦撄搀撺携摄攒挛摊挡搅揽考叩叙教敚败叙敌数驱"
+                "敛毙敩斓斩断于旗既祸时春升昏时晋昼晕晖旸畅暂昵晔历昙晓向暧旷叠昽晒书会期望胧术朵"
+                "东锨台拐栅拐查柳刊柏筏桑杯柳杆栀枧条枭棁弃棋枨枣栋㭎栈栖梾桠碇㭏棕缄笺杨枫楦桢业"
+                "极矩干杩荣榅桤构枪杠桌梿椠椁椮桨椢椝桩乐枞梁楼标枢㭤样榝㭴桪朴树桦椫桡桥橛机椭横"
+                "檩柽档桧槚检樯梼台槟柠槛柜凳橹榈栉椟橼栎橱槠栌枥橥榇蘖栊榉樱栏榉权椤栾榄郁棂款钦"
+                "叹欧敛欤欢岁历历归殁夭残殒殇㱮殚僵殓殡㱩歼杀壳壳毁殴绒球毵牦毡毡氇气氢氩氲冰泛泛"
+                "污污决没冲况溯泄汹浃泾莅涚凉凄泪浙渌净凌沦渊涞浅沈涣减沨涡测浑凑浈涌汤涅沩准沟温"
+                "浉涢湿沧灭涤荥汇淫沪滞渗卤浒浐滚满渔溇沤汉涟渍涨溆渐浆颍漱泼洁沩㴋潜润浔溃滗涠涩"
+                "涩浇涝沄涧渑泽滪泶浍淀㳠浊浓㳡涩湿泞溁蒙浕济涛㳔滥潍滨阔溅泺滤澛滢渎㲿泻沈浏濒泸"
+                "沥潇潆潴泷濑弥潋澜沣滠法洒漓滩灏漤㳕湾滦滟滟灾为乌灾烃无炼煮炜暖烟茕焕烦炀㶽煴熙"
+                "荧炝热颎炽烨焰灯炖烧烫焖营灿毁烛烩㶶熏烬焘烁炉烨烂争为爷尔床墙笺窗闸榜窗牍它抵牵"
+                "荦牦犊牺状徇狭狈悍狰猿犹狲犸呆狱狮奖毙狷独狯猃狝狞㺍获猎犷兽獭献猕猡妙现盏雕珐珲"
+                "玳玮玚琐瑶莹玛琅玱琏琎瑠玑瑷珰㻅环玙瑸玺璇琼珑璎瓒瓯砖瓮罂尝产产苏宁亩亩亩毕略画"
+                "亩异留画当畴叠疏肛痱蛔痉酸痳痹疴痖愈疯疡痪喑瘗疮疟瘆疭瘘瘘疗憔瘤痨痫废瘅愈疠瘪痴"
+                "痒疖症疬癞癣瘿瘾痈瘫癫发皂皋皑皓疱鼓皲皱杯盍碗盗盏尽监盘卢荡视真视眦众困睁睐眷睾"
+                "眯翳眍䁖瞒了瞆睑瞅蒙眬瞰瞩矫炮朱硁硖砗砚埼硕砧砀砜确码䂵硙砖碌硵碜碛矶硗䃅硚硷础"
+                "碍矿砺砾矾砻秘算禄祸祯祎祃御禅礼祢祷秃籼年秋只税秆粳䅉棱禀糯秸种称稿谷䅟稣积颖秾"
+                "穑秽糯颓稳获穞阱窗窝洼穷窑窑窎窭窥窗窜窍窦灶窃并俟竖竞笔笋策笕筒箸䇲个笺筝帚棰节"
+                "范筑箧筼箬筿笃筛筚箦篓蓑篡箪简篑箫簪檐筜签帘篮筹藤䉤箓篯箨籁笼签笾簖篱箩吁秕妆粤"
+                "粽糁粪粮团粝籴粜纟纠纪纣约红纡纥纨纫纹纳纽纾纯纰纼纱纮纸级纷纭纴纺扎䌷扎细绂绁绅"
+                "纻绍绀绋绐绌终弦组䌹绊绗绁结绝绦绔绞络绚给绒绖统丝绛绝绢绑绡绠绨绣绤绥䌼捆经综缍"
+                "绿绸绻线绶维绹绾纲网绷缀彩纶绺绮绽绰绫绵绲缁紧绯繁绿绪绬绱缃缄缂线绵缉缎缔缗缘褓"
+                "缌编缓缅纬缑缈练缏缇致缊萦缙缢缒绉缣缊缞缚缜缟缛县绦缝缡缩纵缧䌸纤缦絷缕缥总绩绷"
+                "缫缪缯织缮伞翻缭绕绣缋襁绳绘系茧缰缳缲缴䍁绎继缤缱䍀颣缬纩续累缠缨才纤缵缆线钵䓨"
+                "樽坛瓮罂坛罚骂罢罚罗罴羁芈羌绒群羟羡义膻翅习玩翚翱翘翙锄耧耢圣闻联聪声耸聩聂职聍"
+                "听聋肃肯胳胚胸脆胁胁脉吻胫唇修脱胀胼肾胨脶脑肿脚肠腽肠腘肤䏝胶腻胆脍脓腊脸臀脐膑"
+                "膘腊胭胪裸脏脔臜卧临皋台与兴举旧铺馆船舱樯舣舰橹舻艰艳花刍荔兹荆豆庄茎荚苋华庵烟"
+                "苌莱万萱荝莴叶荭参荮苇药荤搜莼莳蒀莅苍荪席盖参莲苁莼荜卜蒂参蒌蒋葱茑荫荨蒇荞荬芸"
+                "莸荛萼蒉荡芜萧蓣萱蕰荟蓟芗姜蔷荙莶荐萨䓕苧䓓苔荠蓝荩艺药薮䓖蕴苈蔼蔺萱萚蕲芦苏蕴"
+                "苹萱苏藓蔹茏花兰蓠萝蔂处虚虏号亏虬蛔蛔蛱蜕蚬螂蛔蝶蚀猬虾虱猿虻蜗蛳融蚂蚊萤䗖蝼螀"
+                "蚊蛰蟆蝈螨虮蝉蛲虫蛏蚁蚃蝇虿蝎蟹蛴蝾茧蚝蜡蛎蟏蜂蛊蚕蛮衄众脉蔑术同胡卫冲卫邪衮帙"
+                "衽袅袷里补装裙里制复裈袆袅裤裢褛亵褒裥裥杂袯袄裣裆褴袜摆衬袭襕霸核羁见觃规觅觅视"
+                "觇觋觍觎睹亲觊觏觐觑觉览觌观抵觞觯触讠订讣计讯讧讨讦讱训讪讫托记讹讶讼䜣诀讷讻访"
+                "设许诉诃诊注证诂诋讵诈诒诏评诐诇诎诅词咏诩询诣试诗诧诟诡诠诘话该详诜酬诙诖诔诛诓"
+                "夸志认诳诶诞悖诱诮语诚诫诬误诰诵诲说说谁课谇诽谊訚调谄谆谈诿请诤诹诼谅论谂谀谍谞"
+                "谝谥诨谔谛谐谏谕咨讳谙谌讽诸谚谖诺谋谒谓誊诌谎歌谜谧谑谡谤谦谥讲谢谣谣谟谪谬谫讴"
+                "谨谩哗证讹谲讥撰谮识谯谭谱噪谵毁译议谴护诪䛓誉谫读谪谉变詟䜩雠雠谗让谰谶赞谠谳托"
+                "咨岂竖丰艳艳猪豮狸猫䝙獾贝贞贠负财贡贫货贩贪贯责贮贳赀贰贵贬买贷贶费贴贻贸贺贲赂"
+                "赁贿赅资贾恤贼赈赊宾赇赒赉赞赐赏赔赓贤卖贱赋赕质赍账赌䞐赖赗赍赚赙购赛赜贽赘赟赠"
+                "赞赝赡赢赆赃赑赎赝赣赃赪趁赶赵趋趱迹跺胫践碰逾踊跄蹄跸迹跖蹒踪糟蹴跷跶趸踌跻跃䟢"
+                "踯跞踬蹰跹蹑蹿躜躏耽躬裸躯车轧轨军轪轩轫轭软轷轸轱轴轵轺轲轶轼较辂辁辀载轾辄挽辅"
+                "轻辄辆辎辉辋辍辊辇辈轮辌软辑辏输辐辒辗舆辒毂辖辕辘转辙轿辚轰辔轹轳罪辣辞办辞辫辩"
+                "农农回移迥迳这连回奔迸周进侦游运过达违遥逊递远溯适遁迟绕迁选遗辽迈还迩边逻逦郏邮"
+                "郓乡邹邬郧邓郑邻郸邺郐邝酂郦鸩酬腌盏醇酝丑酝蒏糖医酱酰酦酬宴酿衅酾酽释厘钅钆钇钌"
+                "钊钉钋针钓钐扣钏钒焊钗钍钕钎䥺钯钫钘钭钥钚钠钝钩钤钣钑钞钮钧钟钙钬钛钪铌铈钶铃钴"
+                "钹铍钰钸铀钿钾铁巨钻铊铉铇铋铂钷钳铆铅钺钵钩钲鿭钼钽锫铏铰铒铬铪银铳铜铚铣铨铢铭"
+                "铫铦衔铑铷铱铟铵铥铕铯铐铞焊锐销锈锑锉铝锒锌钡铤铗锋铻锊锓铘锄锃锔锇铓铺锐铖锆锂"
+                "铽锍锯钢锞录锖锫锩铔锥锕锟锤锱铮锛锬锭锜钱锦锚锠锡锢错录锰表铼镎锝锨锪钫钔锴锳炼"
+                "锅镀锷铡钖锻锽锸锲锘锹锹锾鉴键锶锗针钟镁锿镅镑镰镕锁枪镉锤镈镃钨蓥镏铠铩锼镐镇镇"
+                "镒镋镍镓鿔镌锁镎镞旋链镆镙镠镝铿锵镗镘镛铲镜镖镂錾镚铧镤镪䥽锈铙铴镣铹镦镡钟镫镢"
+                "镨䦅锎锏镄镌镰䦃镯镭铁镮铎铛镱铸鿭镬镔鉴鉴镲锧钻矿镴铄镳刨镥镧钥镵镶罐镊镩锣钻銮"
+                "凿镢镋巨钟旋长门闩闪闫闬闭开闶闳闰闲闲间闵闸闹阂阁合阀哄闺闽阃阆闾阅阅阊阉阎阏阍"
+                "阈阌阒板暗闱阔阕阑阇阗阘闿阖阙闯窥关阚阓阐辟阛闼厄坑峭陉陕陕升阵阴陈陆堙阳狭阴堤"
+                "陧队阶陨坞际邻随险陦隐陇隶隶只隽虽双雏杂鸡离难云电沾霡雾霁雳霭叇灵叆靓静靔腼靥韧"
+                "韧鼗巩绱秋鞋鞒缰鞑千袜鞯韦韧韨韩韪韬鞲韫袜韭韵响页顶顷项顺顸须顼颂颀颃预顽颁顿颇"
+                "领颌额颉颐颏头颒颊颋颕颔颈颓频赖颓颗悴腮题额颚颜颙颛颜愿颡颠类颟颢憔顾颤颥显颦颅"
+                "颞颧风飐飑飒台刮飓飔飏飖飕飗飘飘飙飚飞翻饣饥饤饲饦饨饪饫饬饭飧饮饴饲饱饰饳饪饺饸"
+                "饼糍饷养饵饹饻饽馁饿馂饾余肴馄馃饯馅馆糊糇饧喂馉馇糖馎糕饩馈馏馊馌馍馒馐馑馓馈馔"
+                "膳饥饶飨餍馍馋馕余马驭冯驮驰驯驲驳驱驻驽驹驵驾骀驸驶驼驷骂骈骇骃骆骎骏骋骍骓骔骒"
+                "骑骐验骛骗鬃骙䯄骞骘骝腾驺骚骟骡蓦骜骖骠骢驱骅骕骁骣骄验骡惊驿骤驴骧骥骦骊骉肮腿"
+                "鲠膀髅脏体髌髋髯发剃松鬃胡须鬓斗斗闹哄阋斗阄郁郁鬶魉魇鱼鱽鱾鲀鲁鲂鱿鲄鲅鲆鲌鲉鲏"
+                "鲇鲐鲍鲋鲊鲒鲘鲞鲕䲟鲖鲔鲛鲑鲜鲓鲪鲝鲧鲠鲩鲤鲨鲬鲻鲯鲭鲞鲷鲴鲱鲵鲲鲳鲸鲮鲰鲶鲺鳀"
+                "鲫鳊鳈鲗鳂䲠鲽鳇䲡鳅鲾鳄鳆鳃鳁鳒鳑鳋鲥鳏䲢鳎鳐鳍鳁鲢鳌鳓鳘鲦鲣鲹鳗鳛鳔鳉鳙鳕鳖鳟"
+                "鳝鳜鳞鲟鲼鲎鲙鳣鳡鳢鲿鲚鳠鳄鲈鲡鸟凫鸠凫鸤凤鸣鸢䴓鸩鸨雁鸦鸰鸵鸳鸲鸮鸱鸪鸯鸭鸸鸹"
+                "鸻䴕鸿鸽䴔鸺鸼鹀鹃鹆鹁鹈鹅鹅鹄鹉鹌鹏鹐鹎雕鹊鸦鹓鹍䴖鸫鹑鹒鹋鹙鹕鹗鹖鹛鹜䴗鸧莺鹟"
+                "鹤鹠鹡鹘鹣鹚鹚鹢鹞鸡䴘䴘鹝鹧鹥鸥鸷鹨鸶鹪鹔鹩燕鹫鹇鹇鹬鹰鹭鸴㶉鹯䴙鹱莺鹲鸬鹴鹦鹳"
+                "鹂鸾卤咸鹾碱碱盐丽麦麸面面曲曲面曲面么么黄黉点党黪霉黡黩黾鼋鼌蛙鳌鳖鼍冬鼹齐斋赍"
+                "齑齿龀龁龂龅龇龃龆龄出龈啮龊龉龋腭龌龙厐庞䶮龚龛龟䜤䲤鿒“”";

    /** 繁体转简体：地名反查接口对多数地区返回繁体，显示前统一转换 */
    static String toSimple(String s) {
        if (s == null) return "";
        char[] cs = s.toCharArray();
        // TRAD/SIMP 均为纯 BMP 等长串，indexOf 的 UTF-16 索引在两串中一一对应
        for (int i = 0; i < cs.length; i++) {
            int k = TRAD.indexOf(cs[i]);
            if (k >= 0) cs[i] = SIMP.charAt(k);
        }
        return new String(cs);
    }

    /** 归一化地名：完整繁简转换 + 去后缀 */
    private static String norm(String s) {
        if (s == null) return "";
        return toSimple(s).replace("市", "").replace("县", "").replace("自治州", "").trim();
    }

    /** 仅取 IP 归属地的省市文本，用作显示标签兜底 */
    static String ipLabel() {
        IpResult ip = queryIp();
        if (ip == null || ip.city == null || ip.city.length() == 0) return null;
        String region = ip.region == null ? "" : ip.region;
        region = region.replace("省", "").replace("市", "").replace("自治区", "");
        String city = ip.city.replace("市", "");
        if (region.length() > 0 && !region.equals(city)) return region + " · " + city;
        return city;
    }

    private static final class IpResult {
        double lat;
        double lon;
        String city;
        String region;
    }

    private static IpResult queryIp() {
        HttpURLConnection conn = null;
        try {
            String url = "http://ip-api.com/json/?lang=zh-CN&fields=status,city,regionName,lat,lon";
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONObject o = new JSONObject(sb.toString());
            if (!"success".equals(o.optString("status"))) return null;
            IpResult r = new IpResult();
            r.lat = o.getDouble("lat");
            r.lon = o.getDouble("lon");
            r.city = o.optString("city", "");
            r.region = o.optString("regionName", "");
            return r;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
