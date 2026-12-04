package cafe.admin;

import cafe.common.*;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 관리자 노트북에서 여는 TCP 서버.
 * 회원 프로그램은 한 줄짜리 텍스트 명령(Protocol 참고)을 보내고, 서버는 한 줄로 응답한다.
 * 메뉴/주문 상태가 바뀌면 로그인된 모든 클라이언트에게 PUSH 메시지를 보낸다.
 */
public class CafeServer {
    private final DataStore store;
    private final Object memberActionLock = new Object();
    private final Set<ClientHandler> clients = ConcurrentHashMap.newKeySet();
    private volatile Consumer<String> log = s -> {};
    private volatile Runnable onClientsChanged = () -> {};
    private ServerSocket server;
    private volatile boolean running;
    private volatile int maxClients = Protocol.MAX_CLIENTS;   // 동시 로그인 최대 인원

    // ---------------------------------------------------------------- 장시간 미사용 자동 로그아웃
    private volatile long idleTimeoutMs = Protocol.IDLE_TIMEOUT_MINUTES * 60_000L;
    private ScheduledExecutorService idleChecker;
    /**
     * PUSH 를 받으면 회원 화면이 자동으로 보내는 새로고침 요청.
     * 이 요청들은 회원이 직접 한 행동이 아니므로 "활동"으로 세지 않는다.
     * (세면 주문이 바뀔 때마다 모든 회원이 활동 중으로 보여 자동 로그아웃이 되지 않는다)
     */
    private static final Set<String> AUTO_REFRESH = Set.of("PING", "MENU", "MYORDERS", "QUEUE", "NOTICES", "CUSTOMS", "STAMPS");

    // ---------------------------------------------------------------- 접속 통계 (하루 기준)
    private LocalDate statsDate = LocalDate.now();
    private int todayLogins;                                   // 오늘 로그인 성공 횟수
    private final Set<String> todayMembers = new HashSet<>();  // 오늘 접속한 회원 학번 (중복 제외)
    private int peakConcurrent;                                // 오늘 최대 동시 접속자 수
    private LocalTime peakTime;                                // 최대 동시 접속을 기록한 시각

    private final DataStore.Listener pushListener = new DataStore.Listener() {
        @Override public void menuChanged() { broadcast(Protocol.pack("PUSH", "MENU")); }
        @Override public void orderChanged(Order o) {
            // 마지막 칸(f[5])은 화면에 보여 줄 당일 대기번호
            broadcast(Protocol.pack("PUSH", "ORDER", String.valueOf(o.no), o.status.name(), o.memberId,
                    String.valueOf(o.displayNo())));
        }
    };

    public CafeServer(DataStore store) { this.store = store; }

    public String forceWithdraw(String id) {
        synchronized (memberActionLock) {
            String err = store.forceWithdraw(id);
            if (err != null) return err;
            for (ClientHandler h : clients) {
                Member m = h.user;
                if (m != null && m.id.equals(id)) h.close();
            }
            return null;
        }
    }

    public void setLog(Consumer<String> log) { this.log = log; }
    public void setOnClientsChanged(Runnable r) { this.onClientsChanged = r; }
    public boolean isRunning() { return running; }

    /** 동시 로그인 최대 인원 (기본값 Protocol.MAX_CLIENTS) */
    public int getMaxClients() { return maxClients; }
    public void setMaxClients(int max) { this.maxClients = Math.max(1, max); }

    /** 자동 로그아웃 기준 시간 (기본값 Protocol.IDLE_TIMEOUT_MINUTES 분). 서버 시작 전에 바꿔야 점검 주기에도 반영된다. */
    public long getIdleTimeoutMillis() { return idleTimeoutMs; }
    public void setIdleTimeoutMillis(long ms) { this.idleTimeoutMs = Math.max(1000, ms); }

    /** 오래 요청이 없는 접속을 찾아 끊는다 (idleChecker 가 주기적으로 호출) */
    private void closeIdleClients() {
        long now = System.currentTimeMillis();
        for (ClientHandler h : clients) {
            if (now - h.lastActive < idleTimeoutMs) continue;
            Member u = h.user;
            if (u != null) {
                log.accept("[자동 로그아웃] " + u.name + " (" + u.id + ") - " + idleText() + " 동안 요청 없음");
            } else {
                log.accept("[자동 정리] 로그인하지 않은 접속 " + h.socket.getRemoteSocketAddress() + " - " + idleText() + " 동안 요청 없음");
            }
            h.close();   // 연결이 끊기면 회원 화면은 기존 "서버와 연결이 끊어졌습니다" 안내를 띄운다
        }
    }

    private String idleText() {
        long sec = idleTimeoutMs / 1000;
        return sec >= 60 && sec % 60 == 0 ? (sec / 60) + "분" : sec + "초";
    }

    public synchronized void start(int port) throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));
        server = ss;
        running = true;
        store.addListener(pushListener);
        Thread t = new Thread(this::acceptLoop, "cafe-accept");
        t.setDaemon(true);
        t.start();
        // 미사용 접속 점검: 기본 1분마다 (기준 시간이 짧으면 그 절반마다)
        long period = Math.max(1000, Math.min(60_000, idleTimeoutMs / 2));
        idleChecker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread th = new Thread(r, "cafe-idle-check");
            th.setDaemon(true);
            return th;
        });
        idleChecker.scheduleAtFixedRate(this::closeIdleClients, period, period, TimeUnit.MILLISECONDS);
        log.accept("서버 시작 (포트 " + port + ")");
    }

    public synchronized void stop() {
        if (!running) return;
        running = false;
        if (idleChecker != null) { idleChecker.shutdownNow(); idleChecker = null; }
        store.removeListener(pushListener);
        try { server.close(); } catch (IOException ignored) {}
        for (ClientHandler h : clients) h.close();
        clients.clear();
        onClientsChanged.run();
        rollOverIfNewDay();
        log.accept("[통계] 오늘 접속 통계 - " + summary());
        log.accept("서버 중지");
    }

    /** 오늘 접속 통계 요약 (관리자 화면 등에서 사용) */
    public synchronized String statsSummary() {
        rollOverIfNewDay();
        return summary();
    }

    /** 로그인 성공 시 통계 반영 */
    private synchronized void recordLogin(Member m) {
        rollOverIfNewDay();
        todayLogins++;
        todayMembers.add(m.id);
        int now = loggedInCount();
        if (now > peakConcurrent) {
            peakConcurrent = now;
            peakTime = LocalTime.now().withNano(0);
            log.accept("[통계] 최대 동시 접속자 갱신: " + now + "명");
        }
    }

    /** 날짜가 바뀌었으면 어제 통계를 로그에 남기고 0부터 다시 센다 */
    private synchronized void rollOverIfNewDay() {
        LocalDate today = LocalDate.now();
        if (today.equals(statsDate)) return;
        log.accept("[통계] " + statsDate + " 마감 - " + summary());
        statsDate = today;
        todayLogins = 0;
        todayMembers.clear();
        peakConcurrent = 0;
        peakTime = null;
    }

    private String summary() {
        return "로그인 " + todayLogins + "회, 방문 회원 " + todayMembers.size() + "명, 최대 동시 접속 "
                + peakConcurrent + "명" + (peakTime == null ? "" : " (" + peakTime + ")");
    }

    /** 로그인 상태인 접속자 수 */
    public int loggedInCount() {
        int c = 0;
        for (ClientHandler h : clients) if (h.user != null) c++;
        return c;
    }

    /** 같은 학번이 이미 로그인 중인지 확인 (중복 로그인 방지) */
    private boolean isLoggedIn(String id, ClientHandler self) {
        for (ClientHandler h : clients) {
            if (h == self) continue;   // 자기 자신(같은 창에서 다시 로그인)은 제외
            Member u = h.user;
            if (u != null && u.id.equals(id)) return true;
        }
        return false;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                s.setKeepAlive(true);
                s.setTcpNoDelay(true);
                ClientHandler h = new ClientHandler(s);
                clients.add(h);
                h.start();
            } catch (IOException e) {
                if (running) log.accept("[오류] 접속 수락 실패: " + e.getMessage());
            }
        }
    }

    private void broadcast(String line) {
        for (ClientHandler h : clients) if (h.user != null) h.send(line);
    }

    /**
     * 관리자 공지를 DB 에 저장하고, 로그인한 모든 회원에게 전송한다. (PUSH|NOTICE|내용|시각)
     * 저장해 두므로 나중에 로그인한 회원도 공지칸에서 볼 수 있다. (NOTICES 요청)
     * @return 문제가 있으면 오류 메시지, 정상 전송이면 null
     */
    public String sendNotice(String message) {
        String msg = message == null ? "" : message.trim();
        if (!running) return "서버가 실행 중이 아닙니다.";
        if (msg.isEmpty()) return "공지 내용을 입력해 주세요.";
        if (msg.length() > Notice.MAX_LENGTH) return "공지는 " + Notice.MAX_LENGTH + "자 이내로 입력해 주세요.";
        Notice n = store.addNotice(msg);
        if (n == null) return "공지를 저장하지 못했습니다. (DB 오류)";
        broadcast(Protocol.pack("PUSH", Protocol.PUSH_NOTICE, n.content, String.valueOf(n.time)));
        log.accept("[공지] " + n.content + " (" + loggedInCount() + "명에게 전송)");
        return null;
    }

    /** 관리자가 공지를 초기화했음을 로그인한 회원에게 알린다 (회원 화면 공지칸이 비워진다) */
    public void noticesCleared() {
        if (running) broadcast(Protocol.pack("PUSH", Protocol.PUSH_NOTICE_CLEAR));
    }

    /**
     * 특정 회원 1명에게만 관리자 메시지를 보낸다. (PUSH|MESSAGE|내용)
     * 중복 로그인 방지 덕분에 같은 학번은 한 곳에만 접속해 있으므로 정확히 한 명에게 간다.
     * @return 문제가 있으면 오류 메시지, 정상 전송이면 null
     */
    public String sendMessage(String memberId, String message) {
        String id = memberId == null ? "" : memberId.trim();
        String msg = message == null ? "" : message.trim();
        if (!running) return "서버가 실행 중이 아닙니다.";
        if (id.isEmpty()) return "메시지를 받을 회원을 선택해 주세요.";
        if (msg.isEmpty()) return "메시지 내용을 입력해 주세요.";
        for (ClientHandler h : clients) {
            Member u = h.user;
            if (u != null && u.id.equals(id)) {
                h.send(Protocol.pack("PUSH", Protocol.PUSH_MESSAGE, msg));
                log.accept("[메시지] " + u.name + "(" + u.id + ")에게: " + msg);
                return null;
            }
        }
        return "현재 접속 중인 회원이 아닙니다.";
    }

    // ---------------------------------------------------------------- 접속자 1명 담당

    private class ClientHandler extends Thread {
        private final Socket socket;
        private final BufferedReader in;
        private final BufferedWriter out;
        volatile Member user;
        volatile long lastActive = System.currentTimeMillis();   // 회원이 마지막으로 직접 요청한 시각

        ClientHandler(Socket socket) throws IOException {
            super("cafe-client-" + socket.getRemoteSocketAddress());
            setDaemon(true);
            this.socket = socket;
            this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        synchronized void send(String line) {
            try {
                out.write(line);
                out.write('\n');
                out.flush();
            } catch (IOException e) {
                close();
            }
        }

        void close() {
            try { socket.close(); } catch (IOException ignored) {}
        }

        @Override public void run() {
            String addr = String.valueOf(socket.getRemoteSocketAddress());
            try {
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = Protocol.unpack(line);
                    if (f.length > 0 && !AUTO_REFRESH.contains(f[0])) lastActive = System.currentTimeMillis();
                    try {
                        switch (f[0]) {
                            case "SIGNUP": case "LOGIN": case "LOGOUT": case "WITHDRAW": case "ORDER": case "CANCEL":
                            case "UPDATE_PROFILE": case "CHANGE_PW":
                                synchronized (memberActionLock) {
                                    if (!socket.isClosed()) handle(f);
                                }
                                break;
                            default:
                                if (!socket.isClosed()) handle(f);
                        }
                    } catch (RuntimeException e) {
                        send(Protocol.pack("ERR", "잘못된 요청입니다."));
                        log.accept("[오류] 요청 처리 실패 " + addr + ": " + e);
                    }
                }
            } catch (IOException ignored) {
                // 연결 종료
            } finally {
                clients.remove(this);
                close();
                if (user != null) {
                    log.accept("접속 종료: " + user.name + " (" + user.id + ")");
                    user = null;
                    onClientsChanged.run();
                }
            }
        }

        private void ok(String... extra) {
            String[] r = new String[extra.length + 1];
            r[0] = "OK";
            System.arraycopy(extra, 0, r, 1, extra.length);
            send(Protocol.pack(r));
        }

        private void err(String msg) { send(Protocol.pack("ERR", msg)); }

        private void handle(String[] f) {
            String cmd = f[0];
            switch (cmd) {
                case "PING":
                    ok();
                    return;
                case "SIGNUP": {
                    String e = store.signup(f[1], f[2], f[3], f[4]);
                    if (e == null) ok(); else err(e);
                    return;
                }
                case "LOGIN": {
                    Member m = store.login(f[1], f[2]);
                    if (m == null) { err("학번 또는 비밀번호가 올바르지 않습니다."); return; }
                    synchronized (CafeServer.this) {
                        // 같은 학번이 이미 접속 중이면 두 번째 로그인은 거절한다
                        if (isLoggedIn(m.id, this)) {
                            err("이미 다른 곳에서 로그인 중인 계정입니다.");
                            log.accept("[차단] 중복 로그인 시도: " + m.name + " (" + m.id + ")");
                            return;
                        }
                        // 동시 접속 인원이 다 찼으면 거절한다 (같은 창에서 다시 로그인하는 경우는 제외)
                        if (user == null && loggedInCount() >= maxClients) {
                            err("접속자가 많습니다. 잠시 후 다시 시도해 주세요. (최대 " + maxClients + "명)");
                            log.accept("[차단] 최대 접속자 초과: " + m.name + " (" + m.id + "), 현재 "
                                    + loggedInCount() + "/" + maxClients + "명");
                            return;
                        }
                        user = m;
                    }
                    log.accept("로그인: " + m.name + " (" + m.id + ")");
                    recordLogin(m);
                    onClientsChanged.run();
                    ok(m.name);
                    return;
                }
                default:
            }
            if (user == null) { err("로그인이 필요합니다."); return; }

            switch (cmd) {
                case "LOGOUT":
                    log.accept("로그아웃: " + user.name + " (" + user.id + ")");
                    user = null;
                    onClientsChanged.run();
                    ok();
                    break;
                case "WITHDRAW": {
                    String e = store.withdraw(user.id, f[1]);
                    if (e == null) {
                        user = null;
                        onClientsChanged.run();
                        ok();
                    } else err(e);
                    break;
                }
                case "PROFILE":   // 내 정보 조회 → OK|이름|이메일
                    ok(user.name, user.email);
                    break;
                case "UPDATE_PROFILE": {   // UPDATE_PROFILE|현재 비밀번호|새 이름|새 이메일
                    String e = store.updateProfile(user.id, f[1], f[2], f[3]);
                    if (e != null) { err(e); break; }
                    Member m = store.findMember(user.id);
                    if (m != null) user = m;
                    onClientsChanged.run();
                    ok(user.name, user.email);
                    break;
                }
                case "CHANGE_PW": {   // CHANGE_PW|현재 비밀번호|새 비밀번호
                    String e = store.changePassword(user.id, f[1], f[2]);
                    if (e != null) { err(e); break; }
                    Member m = store.findMember(user.id);
                    if (m != null) user = m;
                    ok();
                    break;
                }
                case "MENU": {
                    List<MenuItem> menu = store.menuSnapshot();
                    String[] r = new String[menu.size() + 1];
                    r[0] = "OK";
                    for (int i = 0; i < menu.size(); i++) r[i + 1] = Protocol.pack(menu.get(i).toFields());
                    send(Protocol.pack(r));
                    break;
                }
                case "STAMPS":   // 지금까지 모은 스탬프 수 → OK|개수
                    ok(String.valueOf(store.stampCount(user.id)));
                    break;
                case "CUSTOMS": {   // 나만의 메뉴 목록 → OK|커스텀1|커스텀2|...
                    List<CustomMenu> list = store.customMenus(user.id);
                    String[] r = new String[list.size() + 1];
                    r[0] = "OK";
                    for (int i = 0; i < list.size(); i++) r[i + 1] = Protocol.pack(list.get(i).toFields());
                    send(Protocol.pack(r));
                    break;
                }
                case "CUSTOM_ADD": {   // CUSTOM_ADD|이름|메뉴번호|사이즈|샷|요청사항
                    String e = store.addCustomMenu(user.id, f[1], Integer.parseInt(f[2]), f[3], Integer.parseInt(f[4]),
                            f.length > 5 ? f[5] : "");
                    if (e == null) ok(); else err(e);
                    break;
                }
                case "CUSTOM_DEL": {   // CUSTOM_DEL|커스텀번호
                    String e = store.deleteCustomMenu(user.id, Integer.parseInt(f[1]));
                    if (e == null) ok(); else err(e);
                    break;
                }
                case "NOTICES": {   // 최근 공지 → OK|공지1|공지2|... (공지 = 번호|내용|시각, 최신 순)
                    List<Notice> list = store.recentNotices(Protocol.NOTICE_COUNT);
                    String[] r = new String[list.size() + 1];
                    r[0] = "OK";
                    for (int i = 0; i < list.size(); i++) r[i + 1] = Protocol.pack(list.get(i).toFields());
                    send(Protocol.pack(r));
                    break;
                }
                case "QUEUE": {
                    int c = store.queueCount();
                    ok(String.valueOf(c), String.valueOf(c * Protocol.MINUTES_PER_ORDER));
                    break;
                }
                case "ORDER": {
                    try {
                        Order o = store.placeOrder(user, OrderItem.unpackList(f[1]));
                        int ahead = store.aheadOf(o.no);
                        // 마지막 칸(r[4])은 화면에 보여 줄 당일 대기번호
                        ok(String.valueOf(o.no), String.valueOf(ahead),
                                String.valueOf((ahead + 1) * Protocol.MINUTES_PER_ORDER),
                                String.valueOf(o.displayNo()));
                    } catch (DataStore.OrderException e) {
                        err(e.getMessage());
                    }
                    break;
                }
                case "MYORDERS": {
                    List<Order> mine = store.ordersOf(user.id);
                    String[] r = new String[mine.size() + 1];
                    r[0] = "OK";
                    for (int i = 0; i < mine.size(); i++) {
                        Order o = mine.get(i);
                        String[] of = o.toFields();
                        // f[7] = 내 앞 대기 팀 수, f[8] = 화면에 보여 줄 당일 대기번호
                        String[] withAhead = new String[of.length + 2];
                        System.arraycopy(of, 0, withAhead, 0, of.length);
                        withAhead[of.length] = String.valueOf(store.aheadOf(o.no));
                        withAhead[of.length + 1] = String.valueOf(o.displayNo());
                        r[i + 1] = Protocol.pack(withAhead);
                    }
                    send(Protocol.pack(r));
                    break;
                }
                case "CANCEL": {
                    String e = store.cancelOrder(Integer.parseInt(f[1]), user.id);
                    if (e == null) ok(); else err(e);
                    break;
                }
                default:
                    err("알 수 없는 명령입니다.");
            }
        }
    }
}
