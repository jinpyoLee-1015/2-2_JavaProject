package cafe.admin;

import cafe.common.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.Date;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 회원 / 메뉴·재고 / 주문 데이터를 MySQL 에 저장하고 JDBC 로 읽고 쓴다.
 * (예전 CSV 파일 저장 방식을 대체한 버전. 공개 메서드는 그대로라서 서버·화면 코드는 바꿀 필요가 없다.)
 * 변경 메서드는 synchronized 로 한 번에 하나씩 처리하고, 주문/취소는 DB 트랜잭션으로 묶는다.
 */
public class DataStore {

    public interface Listener {
        default void menuChanged() {}
        default void orderChanged(Order o) {}
        default void membersChanged() {}
        /** 주문으로 재고가 LOW_STOCK 개 이하로 막 떨어진 메뉴들 (남은 재고 포함) */
        default void lowStock(List<MenuItem> items) {}
    }

    /** 재고가 이 수 이하이면 '재고 부족'으로 본다 (관리자 경고 기준) */
    public static final int LOW_STOCK = Protocol.LOW_STOCK;

    public static class OrderException extends Exception {
        public OrderException(String msg) { super(msg); }
    }

    private static final String DB_ERROR = "데이터베이스 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.";
    private static final int MYSQL_DUPLICATE_KEY = 1062;
    private static final int MYSQL_CHECK_VIOLATED = 3819;
    private static final String QUEUED_SQL = "('WAITING','MAKING')";

    private static final String ORDER_SELECT =
            "SELECT o.order_no, o.daily_no, o.member_id, o.member_name, o.status, o.order_time, "
                    + "i.menu_id, i.menu_name, i.opt_size, i.shots, i.qty, i.unit_price, i.request "
                    + "FROM orders o LEFT JOIN order_items i ON i.order_no = o.order_no ";

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> log = s -> {};
    /** setLog 전에 생긴 로그 (DB 구조 업데이트 결과 등) */
    private final List<String> startupLog = new ArrayList<>();

    /** DB 에 연결해 보고, 예전 구조면 새 구조로 맞춘 뒤, 메뉴가 비어 있으면 기본 메뉴를 넣는다. */
    public DataStore() throws SQLException {
        migrateSchema();
        seedMenuIfEmpty();
    }

    private void migrateSchema() throws SQLException {
        SchemaMigration m = new SchemaMigration();
        try (Connection c = DBConnect.get()) {
            m.run(c);
        }
        for (String msg : m.messages()) startupLog.add("[DB 업데이트] " + msg);
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }
    public void setLog(Consumer<String> log) {
        this.log = log;
        for (String s : startupLog) log.accept(s);
        startupLog.clear();
    }
    public String getDbInfo() { return DBConnect.describe(); }

    private String dbError(SQLException e) {
        log.accept("[DB 오류] " + e.getMessage());
        return DB_ERROR;
    }

    private void seedMenuIfEmpty() throws SQLException {
        try (Connection c = DBConnect.get();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM menu")) {
            rs.next();
            if (rs.getInt(1) > 0) return;
            String[][] seed = {
                    { "커피", "아메리카노", "2500" }, { "커피", "카페라떼", "3000" },
                    { "커피", "바닐라라떼", "3500" }, { "커피", "카푸치노", "3200" },
                    { "논커피", "초코라떼", "3500" }, { "논커피", "딸기라떼", "3800" },
                    { "에이드/티", "레몬에이드", "3500" }, { "에이드/티", "아이스티", "2800" },
                    { "디저트", "크로플", "3000" } };
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO menu (category, name, price, stock, manual_sold_out) VALUES (?, ?, ?, 30, FALSE)")) {
                for (String[] s : seed) {
                    ps.setString(1, s[0]);
                    ps.setString(2, s[1]);
                    ps.setInt(3, Integer.parseInt(s[2]));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
    }

    /** 관리자 화면용: 사람이 읽기 쉬운 형태의 주문 내역 CSV (엑셀에서 열 수 있도록 BOM 포함) */
    public void exportOrdersCsv(Path file) throws IOException {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        List<String> lines = new ArrayList<>();
        lines.add("﻿" + CsvUtil.line("주문번호", "대기번호(당일)", "학번", "이름", "주문내용", "금액", "상태", "주문시각"));
        for (Order o : ordersSnapshot()) {
            lines.add(CsvUtil.line(String.valueOf(o.no), String.valueOf(o.dailyNo), CsvUtil.text(o.memberId), o.memberName, o.summary(),
                    String.valueOf(o.total()), o.status.label, CsvUtil.text(fmt.format(new Date(o.time)))));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- 회원

    // 비밀번호는 PasswordUtil 로 salt + PBKDF2 해시해서 저장한다. (예전 SHA-256 회원은 로그인할 때 자동 변환)

    /** @return 오류 메시지 (성공이면 null) */
    public String signup(String id, String name, String email, String pw) {
        id = Protocol.clean(id);
        name = Protocol.clean(name);
        email = Protocol.clean(email);
        if (!Protocol.isValidStudentId(id)) return Protocol.STUDENT_ID_ERROR;   // 숫자 10자리만 가입 가능
        if (name.isEmpty() || name.length() > 20) return "이름을 20자 이내로 입력해 주세요.";
        if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) return "이메일 형식이 올바르지 않습니다.";
        if (pw == null || pw.length() < 4) return "비밀번호는 4자 이상이어야 합니다.";
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM members WHERE id = ?")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return "이미 가입된 학번입니다.";
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM members WHERE LOWER(email) = LOWER(?)")) {
                    ps.setString(1, email);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return "이미 가입된 이메일입니다.";
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO members (id, name, email, pw_hash) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, id);
                    ps.setString(2, name);
                    ps.setString(3, email);
                    ps.setString(4, PasswordUtil.hash(pw));
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                if (e.getErrorCode() == MYSQL_DUPLICATE_KEY) return "이미 가입된 학번 또는 이메일입니다.";
                return dbError(e);
            }
        }
        log.accept("회원가입: " + id + " (" + name + ")");
        listeners.forEach(Listener::membersChanged);
        return null;
    }

    public Member login(String id, String pw) {
        id = Protocol.clean(id);
        if (pw == null) return null;
        try (Connection c = DBConnect.get()) {
            Member m;
            try (PreparedStatement ps = c.prepareStatement("SELECT id, name, email, pw_hash FROM members WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    m = new Member(rs.getString("id"), rs.getString("name"),
                            rs.getString("email"), rs.getString("pw_hash"));
                }
            }
            if (!PasswordUtil.verify(m.id, pw, m.pwHash)) return null;
            if (PasswordUtil.needsUpgrade(m.pwHash)) upgradePassword(c, m, pw);
            return m;
        } catch (SQLException e) {
            dbError(e);
            return null;
        }
    }

    /** 예전 방식(SHA-256)으로 저장된 비밀번호를 로그인 성공 시 새 방식(salt + PBKDF2)으로 바꿔 저장 */
    private void upgradePassword(Connection c, Member m, String pw) {
        try (PreparedStatement ps = c.prepareStatement("UPDATE members SET pw_hash = ? WHERE id = ? AND pw_hash = ?")) {
            ps.setString(1, PasswordUtil.hash(pw));
            ps.setString(2, m.id);
            ps.setString(3, m.pwHash);   // 그사이 다른 곳에서 바뀌었으면 덮어쓰지 않는다
            if (ps.executeUpdate() > 0) log.accept("비밀번호 저장 방식 변경 (SHA-256 → PBKDF2): " + m.id);
        } catch (SQLException e) {
            dbError(e);   // 실패해도 로그인은 그대로 성공 (다음 로그인 때 다시 시도)
        }
    }

    /** @return 오류 메시지 (성공이면 null) */
    public String withdraw(String id, String pw) {
        synchronized (this) {
            Member m = login(id, pw);
            if (m == null) return "비밀번호가 올바르지 않습니다.";
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM orders WHERE member_id = ? AND status IN ('WAITING','MAKING','READY')")) {
                    ps.setString(1, m.id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) return "진행 중인 주문이 있어 탈퇴할 수 없습니다.";
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM members WHERE id = ?")) {
                    ps.setString(1, m.id);
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                return dbError(e);
            }
        }
        log.accept("회원탈퇴: " + id);
        listeners.forEach(Listener::membersChanged);
        return null;
    }

    /** 학번으로 회원 한 명을 읽는다. (없거나 DB 오류면 null) */
    public Member findMember(String id) {
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement("SELECT id, name, email, pw_hash FROM members WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Member(rs.getString("id"), rs.getString("name"),
                        rs.getString("email"), rs.getString("pw_hash"));
            }
        } catch (SQLException e) {
            dbError(e);
            return null;
        }
    }

    /**
     * 내 정보(이름·이메일) 수정. 본인 확인을 위해 현재 비밀번호가 필요하다.
     * 학번은 로그인 아이디(기본키)라서 바꾸지 않는다.
     * 지난 주문의 member_name 은 주문 당시 이름 그대로 남는다. (기록 보존)
     * @return 오류 메시지 (성공이면 null)
     */
    public String updateProfile(String id, String pw, String name, String email) {
        name = Protocol.clean(name);
        email = Protocol.clean(email);
        if (name.isEmpty() || name.length() > 20) return "이름을 20자 이내로 입력해 주세요.";
        if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) return "이메일 형식이 올바르지 않습니다.";
        synchronized (this) {
            Member m = login(id, pw);
            if (m == null) return "비밀번호가 올바르지 않습니다.";
            if (m.name.equals(name) && m.email.equals(email)) return "바뀐 내용이 없습니다.";
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM members WHERE LOWER(email) = LOWER(?) AND id <> ?")) {
                    ps.setString(1, email);
                    ps.setString(2, m.id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return "이미 다른 회원이 사용 중인 이메일입니다.";
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE members SET name = ?, email = ? WHERE id = ?")) {
                    ps.setString(1, name);
                    ps.setString(2, email);
                    ps.setString(3, m.id);
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                if (e.getErrorCode() == MYSQL_DUPLICATE_KEY) return "이미 다른 회원이 사용 중인 이메일입니다.";
                return dbError(e);
            }
            log.accept("회원정보 수정: " + m.id + " (" + m.name + " → " + name + ")");
        }
        listeners.forEach(Listener::membersChanged);
        return null;
    }

    /**
     * 비밀번호 변경. 현재 비밀번호를 확인한 뒤 새 비밀번호를 PBKDF2 로 저장한다.
     * @return 오류 메시지 (성공이면 null)
     */
    public String changePassword(String id, String currentPw, String newPw) {
        if (newPw == null || newPw.length() < 4) return "새 비밀번호는 4자 이상이어야 합니다.";
        if (newPw.equals(currentPw)) return "새 비밀번호가 현재 비밀번호와 같습니다.";
        synchronized (this) {
            Member m = login(id, currentPw);
            if (m == null) return "현재 비밀번호가 올바르지 않습니다.";
            try (Connection c = DBConnect.get();
                 PreparedStatement ps = c.prepareStatement("UPDATE members SET pw_hash = ? WHERE id = ?")) {
                ps.setString(1, PasswordUtil.hash(newPw));
                ps.setString(2, m.id);
                ps.executeUpdate();
            } catch (SQLException e) {
                return dbError(e);
            }
        }
        log.accept("비밀번호 변경: " + id);
        return null;
    }

    public String forceWithdraw(String id) {
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM orders WHERE member_id = ? AND status IN ('WAITING','MAKING','READY')")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) return "진행 중인 주문이 있어 강제 탈퇴할 수 없습니다.";
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM members WHERE id = ?")) {
                    ps.setString(1, id);
                    if (ps.executeUpdate() == 0) return "이미 탈퇴했거나 존재하지 않는 회원입니다.";
                }
            } catch (SQLException e) {
                return dbError(e);
            }
        }
        log.accept("관리자 회원 강제 탈퇴: " + id);
        listeners.forEach(Listener::membersChanged);
        return null;
    }

    public List<Member> membersSnapshot() {
        List<Member> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, name, email, pw_hash FROM members ORDER BY joined_at, id")) {
            while (rs.next()) {
                list.add(new Member(rs.getString("id"), rs.getString("name"),
                        rs.getString("email"), rs.getString("pw_hash")));
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    // ---------------------------------------------------------------- 메뉴 / 재고

    /**
     * 재고 변동 한 줄을 stock_log 에 남긴다. (재고를 바꾼 것과 같은 연결·트랜잭션에서 호출)
     * 기록에 실패해도 주문·재고 수정 자체는 막지 않는다. (MySQL 은 실패한 문장 하나만 무효가 되고 트랜잭션은 계속된다)
     */
    private void logStock(Connection c, int menuId, String menuName, int change, int after,
                          StockLog.Reason reason, int orderNo) {
        if (change == 0) return;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO stock_log (menu_id, menu_name, change_qty, stock_after, reason, order_no) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setInt(1, menuId);
            ps.setString(2, menuName);
            ps.setInt(3, change);
            ps.setInt(4, Math.max(0, after));
            ps.setString(5, reason.name());
            if (orderNo > 0) ps.setInt(6, orderNo); else ps.setNull(6, Types.INTEGER);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.accept("[DB 오류] 재고 변동 기록 실패 (" + menuName + "): " + e.getMessage());
        }
    }

    /** 지금 재고 (메뉴가 없으면 -1) */
    private static int currentStock(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT stock FROM menu WHERE id = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    /**
     * 재고 변동 기록 (최신 순).
     * @param menuId 이 메뉴만 (null 이면 전체)
     */
    public List<StockLog> stockLogs(Integer menuId, int limit) {
        List<StockLog> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT l.log_no, l.menu_id, l.menu_name, l.change_qty, l.stock_after, l.reason, l.order_no, "
                             + "o.daily_no, l.created_at FROM stock_log l LEFT JOIN orders o ON o.order_no = l.order_no "
                             + (menuId == null ? "" : "WHERE l.menu_id = ? ")
                             + "ORDER BY l.created_at DESC, l.log_no DESC LIMIT ?")) {
            int i = 1;
            if (menuId != null) ps.setInt(i++, menuId);
            ps.setInt(i, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new StockLog(rs.getInt(1), rs.getInt(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                            StockLog.Reason.fromName(rs.getString(6)), rs.getInt(7), rs.getInt(8), rs.getTimestamp(9).getTime()));
                }
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    /** 재고 변동 기록을 엑셀용 CSV 로 저장 (menuId 가 null 이면 전체 메뉴, 최근 limit 줄) */
    public void exportStockLogCsv(Integer menuId, String title, int limit, Path file) throws IOException {
        List<StockLog> list = stockLogs(menuId, limit);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        List<String> lines = new ArrayList<>();
        lines.add("\uFEFF" + CsvUtil.line("재고 변동 기록", title, list.size() + "건 (최신 순)"));
        lines.add("");
        lines.add(CsvUtil.line("시각", "메뉴", "사유", "변동", "변동 후 재고", "주문 번호", "대기번호"));
        for (StockLog l : list) {
            lines.add(CsvUtil.line(CsvUtil.text(fmt.format(new Date(l.time))), l.menuName, l.reason.label,
                    CsvUtil.text(l.changeText()), String.valueOf(l.stockAfter),
                    l.orderNo > 0 ? String.valueOf(l.orderNo) : "", l.dailyNo > 0 ? String.valueOf(l.dailyNo) : ""));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
        log.accept("재고 변동 기록 CSV 저장: " + title + " → " + file.getFileName());
    }

    private static MenuItem readMenu(ResultSet rs) throws SQLException {
        return new MenuItem(rs.getInt("id"), rs.getString("category"), rs.getString("name"),
                rs.getInt("price"), rs.getInt("stock"), rs.getBoolean("manual_sold_out"));
    }

    /** 메뉴 목록 (관리자가 정한 신메뉴·인기 BEST 표시 포함) */
    public List<MenuItem> menuSnapshot() {
        List<MenuItem> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id, category, name, price, stock, manual_sold_out, is_new, is_best FROM menu ORDER BY id")) {
            while (rs.next()) {
                MenuItem m = readMenu(rs);
                m.isNew = rs.getBoolean("is_new");
                m.isBest = rs.getBoolean("is_best");
                list.add(m);
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    /** 신메뉴 표시 켜기/끄기 (관리자) */
    public void setNewMenu(int id, boolean isNew) {
        setMenuFlag(id, "is_new", isNew, isNew ? "신메뉴 표시: " : "신메뉴 표시 해제: ");
    }

    /** 인기 BEST 표시 켜기/끄기 (관리자) */
    public void setBestMenu(int id, boolean isBest) {
        setMenuFlag(id, "is_best", isBest, isBest ? "인기 BEST 표시: " : "인기 BEST 표시 해제: ");
    }

    /** 메뉴 표시용 켜기/끄기 열(is_new, is_best) 바꾸기. column 은 위 두 메서드에서만 넘기는 고정 값이다 */
    private void setMenuFlag(int id, String column, boolean on, String logText) {
        String name;
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE menu SET " + column + " = ? WHERE id = ?")) {
                    ps.setBoolean(1, on);
                    ps.setInt(2, id);
                    if (ps.executeUpdate() == 0) return;
                }
                name = menuName(c, id);
            } catch (SQLException e) {
                dbError(e);
                return;
            }
        }
        log.accept(logText + name);
        listeners.forEach(Listener::menuChanged);
    }

    // ---------------------------------------------------------------- 스탬프

    /**
     * 회원이 지금까지 모은 스탬프 수 = 수령 완료(DONE)된 주문의 음료 수량 합 (디저트 제외).
     * 주문 기록에서 바로 계산하므로 따로 저장하지 않고, 주문이 취소되면 자동으로 빠진다.
     */
    public int stampCount(String memberId) {
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COALESCE(SUM(i.qty), 0) FROM orders o JOIN order_items i ON i.order_no = o.order_no"
                             + " LEFT JOIN menu m ON m.id = i.menu_id"
                             + " WHERE o.member_id = ? AND o.status = 'DONE'"
                             + " AND (m.category IS NULL OR m.category <> ?)")) {
            ps.setString(1, memberId);
            ps.setString(2, Protocol.STAMP_EXCLUDED_CATEGORY);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            dbError(e);
            return 0;
        }
    }

    // ---------------------------------------------------------------- 나만의 커스텀 메뉴

    /** 회원의 나만의 메뉴 목록 (먼저 저장한 것부터) */
    public List<CustomMenu> customMenus(String memberId) {
        List<CustomMenu> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT cm.custom_no, cm.title, cm.menu_id, m.name, cm.opt_size, cm.shots, cm.request"
                             + " FROM custom_menus cm JOIN menu m ON m.id = cm.menu_id"
                             + " WHERE cm.member_id = ? ORDER BY cm.custom_no")) {
            ps.setString(1, memberId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new CustomMenu(rs.getInt(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                            rs.getString(5), rs.getInt(6), rs.getString(7)));
                }
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    /**
     * 나만의 메뉴 저장
     * @return 문제가 있으면 오류 메시지, 정상 저장이면 null
     */
    public String addCustomMenu(String memberId, String title, int menuId, String size, int shots, String request) {
        String t = Protocol.clean(title);
        String req = OrderItem.cleanRequest(request);
        if (t.isEmpty()) return "나만의 메뉴 이름을 입력해 주세요.";
        if (t.length() > Protocol.MAX_CUSTOM_TITLE) return "이름은 " + Protocol.MAX_CUSTOM_TITLE + "자 이내로 입력해 주세요.";
        if (!Protocol.SIZE_BASIC.equals(size) && !Protocol.SIZE_LARGE.equals(size)) return "사이즈가 올바르지 않습니다.";
        if (shots < 0 || shots > Protocol.MAX_SHOTS) return "샷 추가는 0~" + Protocol.MAX_SHOTS + "개까지 가능합니다.";
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM menu WHERE id = ?")) {
                    ps.setInt(1, menuId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) == 0) return "없는 메뉴입니다.";
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM custom_menus WHERE member_id = ?")) {
                    ps.setString(1, memberId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) >= Protocol.MAX_CUSTOM_MENUS) {
                            return "나만의 메뉴는 " + Protocol.MAX_CUSTOM_MENUS + "개까지 저장할 수 있습니다.";
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO custom_menus (member_id, title, menu_id, opt_size, shots, request) VALUES (?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, memberId);
                    ps.setString(2, t);
                    ps.setInt(3, menuId);
                    ps.setString(4, size);
                    ps.setInt(5, shots);
                    ps.setString(6, req);
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                return dbError(e);
            }
        }
        log.accept("나만의 메뉴 저장: " + memberId + " - " + t);
        return null;
    }

    /** 나만의 메뉴 삭제 (자기 것만 지울 수 있다) */
    public String deleteCustomMenu(String memberId, int customNo) {
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement("DELETE FROM custom_menus WHERE custom_no = ? AND member_id = ?")) {
            ps.setInt(1, customNo);
            ps.setString(2, memberId);
            if (ps.executeUpdate() == 0) return "이미 삭제되었거나 없는 나만의 메뉴입니다.";
        } catch (SQLException e) {
            return dbError(e);
        }
        return null;
    }

    public void addMenu(String category, String name, int price, int stock) {
        synchronized (this) {
            try (Connection c = DBConnect.get();
                 PreparedStatement ps = c.prepareStatement(
                         // 새로 추가한 메뉴는 신메뉴로 표시해 둔다 (관리자가 '신메뉴 표시 / 해제'로 끌 수 있다)
                         "INSERT INTO menu (category, name, price, stock, manual_sold_out, is_new) VALUES (?, ?, ?, ?, FALSE, TRUE)",
                         Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, Protocol.clean(category));
                ps.setString(2, Protocol.clean(name));
                ps.setInt(3, Math.max(0, price));
                ps.setInt(4, Math.max(0, stock));
                ps.executeUpdate();
                try (ResultSet k = ps.getGeneratedKeys()) {
                    if (k.next()) logStock(c, k.getInt(1), Protocol.clean(name), Math.max(0, stock), Math.max(0, stock),
                            StockLog.Reason.NEW_MENU, 0);
                }
            } catch (SQLException e) {
                dbError(e);
                return;
            }
        }
        log.accept("메뉴 추가: " + name);
        listeners.forEach(Listener::menuChanged);
    }

    public void updateMenu(int id, String category, String name, int price, int stock) {
        synchronized (this) {
            try (Connection c = DBConnect.get();
                 PreparedStatement ps = c.prepareStatement(
                         "UPDATE menu SET category = ?, name = ?, price = ?, stock = ? WHERE id = ?")) {
                int before = currentStock(c, id);
                ps.setString(1, Protocol.clean(category));
                ps.setString(2, Protocol.clean(name));
                ps.setInt(3, Math.max(0, price));
                ps.setInt(4, Math.max(0, stock));
                ps.setInt(5, id);
                if (ps.executeUpdate() == 0) return;
                if (before >= 0) logStock(c, id, Protocol.clean(name), Math.max(0, stock) - before, Math.max(0, stock),
                        StockLog.Reason.ADMIN, 0);
            } catch (SQLException e) {
                dbError(e);
                return;
            }
        }
        log.accept("메뉴 수정: " + name);
        listeners.forEach(Listener::menuChanged);
    }

    public void setStock(int id, int stock) {
        String name;
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                int before = currentStock(c, id);
                try (PreparedStatement ps = c.prepareStatement("UPDATE menu SET stock = ? WHERE id = ?")) {
                    ps.setInt(1, Math.max(0, stock));
                    ps.setInt(2, id);
                    if (ps.executeUpdate() == 0) return;
                }
                name = menuName(c, id);
                if (before >= 0) logStock(c, id, name, Math.max(0, stock) - before, Math.max(0, stock), StockLog.Reason.ADMIN, 0);
            } catch (SQLException e) {
                dbError(e);
                return;
            }
        }
        log.accept("재고 수정: " + name + " → " + Math.max(0, stock) + "개");
        listeners.forEach(Listener::menuChanged);
    }

    public void setManualSoldOut(int id, boolean soldOut) {
        String name;
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE menu SET manual_sold_out = ? WHERE id = ?")) {
                    ps.setBoolean(1, soldOut);
                    ps.setInt(2, id);
                    if (ps.executeUpdate() == 0) return;
                }
                name = menuName(c, id);
            } catch (SQLException e) {
                dbError(e);
                return;
            }
        }
        log.accept((soldOut ? "수동 품절 처리: " : "품절 해제: ") + name);
        listeners.forEach(Listener::menuChanged);
    }

    public void deleteMenu(int id) {
        synchronized (this) {
            try (Connection c = DBConnect.get();
                 PreparedStatement ps = c.prepareStatement("DELETE FROM menu WHERE id = ?")) {
                ps.setInt(1, id);
                if (ps.executeUpdate() == 0) return;
            } catch (SQLException e) {
                dbError(e);
                return;
            }
        }
        log.accept("메뉴 삭제: id=" + id);
        listeners.forEach(Listener::menuChanged);
    }

    private static String menuName(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM menu WHERE id = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "id=" + id;
            }
        }
    }

    // ---------------------------------------------------------------- 주문

    /** 주문 읽기: orders + order_items 를 JOIN 으로 한 번에 읽어 Order 객체로 조립한다. */
    private static List<Order> queryOrders(Connection c, String where, Object... args) throws SQLException {
        String sql = ORDER_SELECT + (where == null ? "" : "WHERE " + where + " ") + "ORDER BY o.order_no, i.id";
        Map<Integer, Order> map = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int no = rs.getInt("order_no");
                    Order o = map.get(no);
                    if (o == null) {
                        o = new Order(no, rs.getInt("daily_no"), rs.getString("member_id"), rs.getString("member_name"),
                                new ArrayList<>(), Status.fromName(rs.getString("status")),
                                rs.getTimestamp("order_time").getTime());
                        map.put(no, o);
                    }
                    int menuId = rs.getInt("menu_id");
                    if (!rs.wasNull()) {
                        o.items.add(new OrderItem(menuId, rs.getString("menu_name"), rs.getString("opt_size"),
                                rs.getInt("shots"), rs.getInt("qty"), rs.getInt("unit_price"), rs.getString("request")));
                    }
                }
            }
        }
        return new ArrayList<>(map.values());
    }

    private static Order findOrder(Connection c, int no) throws SQLException {
        List<Order> list = queryOrders(c, "o.order_no = ?", no);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 주문 1건 저장: 재고 확인 → 재고 차감 → 주문/주문상세 저장을 하나의 트랜잭션으로 처리 */
    public Order placeOrder(Member m, List<OrderItem> requested) throws OrderException {
        Order created;
        final List<MenuItem> low = new ArrayList<>();   // 이번 주문으로 재고 부족 기준 이하가 된 메뉴
        synchronized (this) {
            if (requested == null || requested.isEmpty()) throw new OrderException("장바구니가 비어 있습니다.");
            try (Connection c = DBConnect.get()) {
                c.setAutoCommit(false);
                try {
                    Map<Integer, MenuItem> rows = new LinkedHashMap<>();   // 잠근 메뉴 행
                    Map<Integer, Integer> need = new LinkedHashMap<>();
                    List<OrderItem> clean = new ArrayList<>();
                    for (OrderItem it : requested) {
                        MenuItem mi = rows.get(it.menuId);
                        if (mi == null) {
                            mi = lockMenu(c, it.menuId);
                            if (mi == null) throw new OrderException("메뉴가 변경되었습니다. 메뉴를 새로고침해 주세요.");
                            rows.put(mi.id, mi);
                        }
                        if (it.qty < 1 || it.qty > Protocol.MAX_QTY) throw new OrderException("수량이 올바르지 않습니다.");
                        if (it.shots < 0 || it.shots > Protocol.MAX_SHOTS) throw new OrderException("샷 추가 개수가 올바르지 않습니다.");
                        if (mi.isSoldOut()) throw new OrderException("'" + mi.name + "'은(는) 품절입니다.");
                        String size = Protocol.SIZE_LARGE.equals(it.size) ? Protocol.SIZE_LARGE : Protocol.SIZE_BASIC;
                        need.merge(mi.id, it.qty, Integer::sum);
                        // 가격은 항상 서버가 다시 계산한다
                        clean.add(new OrderItem(mi.id, mi.name, size, it.shots, it.qty,
                                OrderItem.calcUnitPrice(mi.price, size, it.shots), it.request));   // 요청사항은 길이만 정리해서 그대로
                    }
                    for (Map.Entry<Integer, Integer> e : need.entrySet()) {
                        MenuItem mi = rows.get(e.getKey());
                        if (mi.stock < e.getValue()) {
                            throw new OrderException("'" + mi.name + "' 재고가 부족합니다. (남은 수량 " + mi.stock + "개)");
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement("UPDATE menu SET stock = stock - ? WHERE id = ?")) {
                        for (Map.Entry<Integer, Integer> e : need.entrySet()) {
                            ps.setInt(1, e.getValue());
                            ps.setInt(2, e.getKey());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    long now = System.currentTimeMillis();
                    Timestamp nowTs = new Timestamp(now);
                    int dailyNo = nextDailyNo(c, nowTs);
                    int no;
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO orders (daily_no, member_id, member_name, status, order_time) VALUES (?, ?, ?, 'WAITING', ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setInt(1, dailyNo);
                        ps.setString(2, m.id);
                        ps.setString(3, m.name);
                        ps.setTimestamp(4, nowTs);
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            no = keys.getInt(1);
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO order_items (order_no, menu_id, menu_name, opt_size, shots, qty, unit_price, request) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                        for (OrderItem it : clean) {
                            ps.setInt(1, no);
                            ps.setInt(2, it.menuId);
                            ps.setString(3, it.name);
                            ps.setString(4, it.size);
                            ps.setInt(5, it.shots);
                            ps.setInt(6, it.qty);
                            ps.setInt(7, it.unitPrice);
                            ps.setString(8, it.request);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    // 재고 변동 기록 + 재고 부족 기준(LOW_STOCK)을 이번에 막 넘었는지 확인
                    for (Map.Entry<Integer, Integer> e : need.entrySet()) {
                        MenuItem mi = rows.get(e.getKey());
                        int after = mi.stock - e.getValue();
                        logStock(c, mi.id, mi.name, -e.getValue(), after, StockLog.Reason.ORDER, no);
                        if (mi.stock > LOW_STOCK && after <= LOW_STOCK) {
                            low.add(new MenuItem(mi.id, mi.category, mi.name, mi.price, after, mi.manualSoldOut));
                        }
                    }
                    c.commit();
                    created = new Order(no, dailyNo, m.id, m.name, clean, Status.WAITING, now);
                } catch (OrderException | SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
            } catch (SQLException e) {
                log.accept("[DB 오류] 주문 저장 실패: " + e.getMessage());
                if (e.getErrorCode() == MYSQL_CHECK_VIOLATED) {
                    // DB 의 CHECK 제약(재고 0 이상, 수량 1 이상 등)이 잘못된 주문을 막은 경우
                    throw new OrderException("주문 내용이 올바르지 않습니다. 메뉴를 새로고침한 뒤 다시 시도해 주세요.");
                }
                throw new OrderException(DB_ERROR);
            }
        }
        log.accept("새 주문 #" + created.no + " (대기번호 " + created.dailyNo + "번) " + m.name + " : " + created.summary());
        listeners.forEach(Listener::menuChanged);
        Order snap = created.copy();
        listeners.forEach(l -> l.orderChanged(snap));
        if (!low.isEmpty()) {
            for (MenuItem mi : low) log.accept("[재고 부족] " + mi.name + " 남은 재고 " + mi.stock + "개");
            listeners.forEach(l -> l.lowStock(low));
        }
        return snap;
    }

    /**
     * 주문 시각이 속한 날의 다음 대기번호 (그날 첫 주문이면 1).
     * 같은 날 주문 행을 잠가서(FOR UPDATE) 동시에 주문이 들어와도 번호가 겹치지 않게 한다.
     * (uq_orders_daily 유니크 키가 한 번 더 막아 준다)
     */
    private static int nextDailyNo(Connection c, Timestamp orderTime) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(daily_no), 0) + 1 FROM orders WHERE order_date = DATE(?) FOR UPDATE")) {
            ps.setTimestamp(1, orderTime);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** 메뉴 행을 잠그고(FOR UPDATE) 읽는다. 없으면 null. */
    private static MenuItem lockMenu(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, category, name, price, stock, manual_sold_out FROM menu WHERE id = ? FOR UPDATE")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readMenu(rs) : null;
            }
        }
    }

    /**
     * 주문 취소. memberId 가 null 이면 관리자 취소.
     * @return 오류 메시지 (성공이면 null)
     */
    public String cancelOrder(int no, String memberId) {
        Order snap;
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                c.setAutoCommit(false);
                try {
                    String owner;
                    Status status;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT member_id, status FROM orders WHERE order_no = ? FOR UPDATE")) {
                        ps.setInt(1, no);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) { c.rollback(); return "주문을 찾을 수 없습니다."; }
                            owner = rs.getString("member_id");
                            status = Status.fromName(rs.getString("status"));
                        }
                    }
                    if (memberId != null && !owner.equals(memberId)) { c.rollback(); return "본인의 주문만 취소할 수 있습니다."; }
                    if (status.isFinished()) { c.rollback(); return "이미 처리된 주문입니다."; }
                    if (memberId != null && status != Status.WAITING) { c.rollback(); return "제조가 시작된 주문은 취소할 수 없습니다."; }

                    // 재고 복구 (이미 삭제된 메뉴는 UPDATE 대상이 없으므로 그냥 건너뜀)
                    Map<Integer, Integer> back = new LinkedHashMap<>();   // 메뉴 → 돌려줄 수량
                    try (PreparedStatement sel = c.prepareStatement(
                            "SELECT menu_id, SUM(qty) FROM order_items WHERE order_no = ? GROUP BY menu_id")) {
                        sel.setInt(1, no);
                        try (ResultSet rs = sel.executeQuery()) {
                            while (rs.next()) back.put(rs.getInt(1), rs.getInt(2));
                        }
                    }
                    try (PreparedStatement upd = c.prepareStatement("UPDATE menu SET stock = stock + ? WHERE id = ?")) {
                        for (Map.Entry<Integer, Integer> e : back.entrySet()) {
                            upd.setInt(1, e.getValue());
                            upd.setInt(2, e.getKey());
                            if (upd.executeUpdate() > 0) {   // 메뉴가 남아 있을 때만 기록
                                logStock(c, e.getKey(), menuName(c, e.getKey()), e.getValue(), currentStock(c, e.getKey()),
                                        StockLog.Reason.CANCEL, no);
                            }
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement("UPDATE orders SET status = 'CANCELED' WHERE order_no = ?")) {
                        ps.setInt(1, no);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
                snap = findOrder(c, no);
            } catch (SQLException e) {
                return dbError(e);
            }
        }
        log.accept("주문 취소 #" + no + (memberId == null ? " (관리자)" : " (회원)"));
        listeners.forEach(Listener::menuChanged);
        if (snap != null) listeners.forEach(l -> l.orderChanged(snap));
        return null;
    }

    /**
     * 상태를 앞 단계로 변경 (접수 대기 > 제조 중 > 수령 가능 > 수령 완료).
     * @return 오류 메시지 (성공이면 null)
     */
    public String setStatus(int no, Status next) {
        if (next == Status.CANCELED) return cancelOrder(no, null);
        Order snap;
        synchronized (this) {
            try (Connection c = DBConnect.get()) {
                c.setAutoCommit(false);
                try {
                    Status cur;
                    try (PreparedStatement ps = c.prepareStatement("SELECT status FROM orders WHERE order_no = ? FOR UPDATE")) {
                        ps.setInt(1, no);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) { c.rollback(); return "주문을 찾을 수 없습니다."; }
                            cur = Status.fromName(rs.getString(1));
                        }
                    }
                    if (cur.isFinished()) { c.rollback(); return "이미 종료된 주문입니다."; }
                    if (next.ordinal() <= cur.ordinal()) { c.rollback(); return "이전 단계로 되돌릴 수 없습니다."; }
                    try (PreparedStatement ps = c.prepareStatement("UPDATE orders SET status = ? WHERE order_no = ?")) {
                        ps.setString(1, next.name());
                        ps.setInt(2, no);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
                snap = findOrder(c, no);
            } catch (SQLException e) {
                return dbError(e);
            }
        }
        log.accept("주문 #" + no + " → " + next.label);
        if (snap != null) listeners.forEach(l -> l.orderChanged(snap));
        return null;
    }

    public List<Order> ordersSnapshot() {
        try (Connection c = DBConnect.get()) {
            return queryOrders(c, null);
        } catch (SQLException e) {
            dbError(e);
            return new ArrayList<>();
        }
    }

    public List<Order> ordersOf(String memberId) {
        try (Connection c = DBConnect.get()) {
            return queryOrders(c, "o.member_id = ?", memberId);
        } catch (SQLException e) {
            dbError(e);
            return new ArrayList<>();
        }
    }

    /** 현재 대기열(접수 대기 + 제조 중) 주문 수 */
    public int queueCount() {
        try (Connection c = DBConnect.get();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM orders WHERE status IN " + QUEUED_SQL)) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            dbError(e);
            return 0;
        }
    }

    /** 해당 주문보다 앞에서 대기 중인 주문 수 (이미 제조가 끝났으면 0) */
    public int aheadOf(int no) {
        try (Connection c = DBConnect.get()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT status FROM orders WHERE order_no = ?")) {
                ps.setInt(1, no);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || !Status.fromName(rs.getString(1)).isQueued()) return 0;
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM orders WHERE status IN " + QUEUED_SQL + " AND order_no < ?")) {
                ps.setInt(1, no);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        } catch (SQLException e) {
            dbError(e);
            return 0;
        }
    }

    // ---------------------------------------------------------------- 매출 통계

    /** 주문이 하나라도 있는 날짜 목록 (최근 날짜가 먼저) */
    public List<LocalDate> orderDates() {
        List<LocalDate> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT DISTINCT order_date FROM orders ORDER BY order_date DESC")) {
            while (rs.next()) list.add(rs.getDate(1).toLocalDate());
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    // ---------------------------------------------------------------- 관리자 공지

    /**
     * 공지를 DB 에 저장한다. (서버를 껐다 켜도 남고, 나중에 로그인한 회원도 볼 수 있다)
     * @return 저장된 공지 (내용이 비었거나 DB 오류면 null)
     */
    public Notice addNotice(String content) {
        String text = Protocol.clean(content);
        if (text.isEmpty()) return null;
        if (text.length() > Notice.MAX_LENGTH) text = text.substring(0, Notice.MAX_LENGTH);
        long now = System.currentTimeMillis();
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO notices (content, created_at) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, text);
            ps.setTimestamp(2, new Timestamp(now));
            ps.executeUpdate();
            try (ResultSet k = ps.getGeneratedKeys()) {
                k.next();
                return new Notice(k.getInt(1), text, now);
            }
        } catch (SQLException e) {
            dbError(e);
            return null;
        }
    }

    /** 최근 공지 (최신 공지가 먼저) */
    public List<Notice> recentNotices(int limit) {
        List<Notice> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT notice_no, content, created_at FROM notices ORDER BY created_at DESC, notice_no DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Notice(rs.getInt(1), rs.getString(2), rs.getTimestamp(3).getTime()));
                }
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    /** 공지가 있는 날짜와 그날 공지 수 (최근 날짜가 먼저) */
    public LinkedHashMap<LocalDate, Integer> noticeDates() {
        LinkedHashMap<LocalDate, Integer> map = new LinkedHashMap<>();
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT DATE(created_at) AS d, COUNT(*) FROM notices GROUP BY DATE(created_at) ORDER BY d DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) map.put(rs.getDate(1).toLocalDate(), rs.getInt(2));
        } catch (SQLException e) {
            dbError(e);
        }
        return map;
    }

    /** 기간(from ~ to, 두 날짜 포함)에 올린 공지 (올린 순서대로) */
    public List<Notice> notices(LocalDate from, LocalDate to) {
        List<Notice> list = new ArrayList<>();
        try (Connection c = DBConnect.get();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT notice_no, content, created_at FROM notices "
                             + "WHERE created_at >= ? AND created_at < ? ORDER BY created_at, notice_no")) {
            ps.setTimestamp(1, Timestamp.valueOf(from.atStartOfDay()));
            ps.setTimestamp(2, Timestamp.valueOf(to.plusDays(1).atStartOfDay()));   // 끝 날짜 하루 전체 포함
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Notice(rs.getInt(1), rs.getString(2), rs.getTimestamp(3).getTime()));
                }
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return list;
    }

    /** 저장된 모든 공지 (올린 순서대로) */
    public List<Notice> allNotices() {
        return notices(LocalDate.of(2000, 1, 1), LocalDate.of(2999, 12, 31));
    }

    /**
     * 공지를 모두 삭제하고 번호도 1번부터 다시 시작한다. (매일 오픈 때 초기화용, 되돌릴 수 없음)
     * 지우기 전에 exportNoticesCsv(null, 0, 파일) 로 전체 공지를 CSV 로 보관해 두는 것을 권장한다.
     * @return 삭제한 공지 수 (DB 오류면 -1)
     */
    public synchronized int clearNotices() {
        try (Connection c = DBConnect.get(); Statement st = c.createStatement()) {
            int n = st.executeUpdate("DELETE FROM notices");
            st.executeUpdate("ALTER TABLE notices AUTO_INCREMENT = 1");
            log.accept("공지 초기화: " + n + "건 삭제");
            return n;
        } catch (SQLException e) {
            dbError(e);
            return -1;
        }
    }

    /**
     * 공지 목록을 엑셀용 CSV 로 저장.
     * @param date  이 날짜의 공지만 저장 (null 이면 아래 limit 기준)
     * @param limit date 가 null 일 때: 최근 공지 limit 개, 0 이하면 저장된 공지 전체 (보관용)
     */
    public void exportNoticesCsv(LocalDate date, int limit, Path file) throws IOException {
        List<Notice> list = date != null ? notices(date, date) : limit > 0 ? recentNotices(limit) : allNotices();
        String title = date != null ? date.format(DateTimeFormatter.ofPattern("yyyy년 MM월 dd일 (E)", Locale.KOREAN)) + " 공지"
                : limit > 0 ? "최근 공지 " + limit + "개"
                : "전체 공지 (보관용, " + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date()) + " 저장)";
        List<String> lines = new ArrayList<>();
        lines.add("\uFEFF" + CsvUtil.line("공지 목록", CsvUtil.text(title), list.size() + "건"));
        lines.add("");
        addNoticeLines(lines, list);
        Files.write(file, lines, StandardCharsets.UTF_8);
        log.accept("공지 CSV 저장: " + title + " → " + file.getFileName());
    }

    /** CSV 에 공지 표 (번호, 날짜, 시각, 내용) 를 붙인다 */
    private static void addNoticeLines(List<String> lines, List<Notice> list) {
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd (E)", Locale.KOREAN);
        SimpleDateFormat time = new SimpleDateFormat("HH:mm");
        lines.add(CsvUtil.line("공지 번호", "날짜", "시각", "내용"));
        for (Notice n : list) {
            Date d = new Date(n.time);
            lines.add(CsvUtil.line(String.valueOf(n.no), CsvUtil.text(day.format(d)), CsvUtil.text(time.format(d)), n.content));
        }
        if (list.isEmpty()) lines.add(CsvUtil.line("(공지 없음)"));
    }

    /** 하루치 매출 통계 */
    public SalesReport salesReport(LocalDate date) {
        return salesReport(date, date);
    }

    /**
     * 기간 매출 통계 (from ~ to, 두 날짜 포함). 취소된 주문은 매출에서 빼고 건수만 따로 센다.
     * 메뉴는 주문 당시 이름(menu_name)으로 묶으므로, 메뉴를 삭제하거나 가격을 바꿔도 지난 통계는 그대로다.
     */
    public SalesReport salesReport(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) { LocalDate t = from; from = to; to = t; }
        java.sql.Date d1 = java.sql.Date.valueOf(from);
        java.sql.Date d2 = java.sql.Date.valueOf(to);
        List<SalesReport.MenuLine> lines = new ArrayList<>();
        List<SalesReport.DayLine> days = new ArrayList<>();
        List<SalesReport.HourLine> hours = new ArrayList<>();
        List<Order> orders = new ArrayList<>();
        int canceled = 0;
        try (Connection c = DBConnect.get()) {
            // 메뉴별 판매 수량·매출
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT i.menu_name, SUM(i.qty) AS qty, SUM(i.qty * i.unit_price) AS amount "
                            + "FROM orders o JOIN order_items i ON i.order_no = o.order_no "
                            + "WHERE o.order_date BETWEEN ? AND ? AND o.status <> 'CANCELED' "
                            + "GROUP BY i.menu_name ORDER BY qty DESC, amount DESC, i.menu_name")) {
                ps.setDate(1, d1);
                ps.setDate(2, d2);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        lines.add(new SalesReport.MenuLine(rs.getString("menu_name"), rs.getInt("qty"), rs.getInt("amount")));
                    }
                }
            }
            // 날짜별 주문 건수·판매 수량·매출
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT o.order_date, COUNT(DISTINCT o.order_no) AS cnt, SUM(i.qty) AS qty, "
                            + "SUM(i.qty * i.unit_price) AS amount "
                            + "FROM orders o JOIN order_items i ON i.order_no = o.order_no "
                            + "WHERE o.order_date BETWEEN ? AND ? AND o.status <> 'CANCELED' "
                            + "GROUP BY o.order_date ORDER BY o.order_date")) {
                ps.setDate(1, d1);
                ps.setDate(2, d2);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        days.add(new SalesReport.DayLine(rs.getDate("order_date").toLocalDate(),
                                rs.getInt("cnt"), rs.getInt("qty"), rs.getInt("amount")));
                    }
                }
            }
            // 시간대별 주문 건수·판매 수량·매출 (기간 안의 모든 날을 시간대별로 합친다)
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT HOUR(o.order_time) AS h, COUNT(DISTINCT o.order_no) AS cnt, SUM(i.qty) AS qty, "
                            + "SUM(i.qty * i.unit_price) AS amount "
                            + "FROM orders o JOIN order_items i ON i.order_no = o.order_no "
                            + "WHERE o.order_date BETWEEN ? AND ? AND o.status <> 'CANCELED' "
                            + "GROUP BY HOUR(o.order_time) ORDER BY h")) {
                ps.setDate(1, d1);
                ps.setDate(2, d2);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        hours.add(new SalesReport.HourLine(rs.getInt("h"), rs.getInt("cnt"), rs.getInt("qty"), rs.getInt("amount")));
                    }
                }
            }
            orders = queryOrders(c, "o.order_date BETWEEN ? AND ? AND o.status <> 'CANCELED'", d1, d2);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM orders WHERE order_date BETWEEN ? AND ? AND status = 'CANCELED'")) {
                ps.setDate(1, d1);
                ps.setDate(2, d2);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    canceled = rs.getInt(1);
                }
            }
        } catch (SQLException e) {
            dbError(e);
        }
        return new SalesReport(from, to, lines, days, hours, orders, canceled);
    }

    /** 하루치 매출 통계를 엑셀용 CSV 로 저장 */
    public void exportSalesCsv(LocalDate date, Path file) throws IOException {
        exportSalesCsv(SalesPeriod.DAY, date, file);
    }

    /** 기간 매출 통계를 엑셀용 CSV 로 저장 (요약 / 날짜별·시간대별 매출 / 메뉴별 판매 / 기간 중 공지 / 주문 목록, BOM 포함) */
    public void exportSalesCsv(SalesPeriod period, LocalDate start, Path file) throws IOException {
        start = period.start(start);
        SalesReport r = salesReport(start, period.end(start));
        SimpleDateFormat timeFmt = new SimpleDateFormat("MM월 dd일 HH시 mm분");
        DateTimeFormatter dayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd (E)", Locale.KOREAN);
        List<String> lines = new ArrayList<>();
        lines.add("\uFEFF" + CsvUtil.line(period.label + " 매출 통계", CsvUtil.text(period.describe(start))));
        lines.add(CsvUtil.line("총 매출", String.valueOf(r.totalAmount())));
        lines.add(CsvUtil.line("판매 수량(잔)", String.valueOf(r.totalQty())));
        lines.add(CsvUtil.line("주문 건수", String.valueOf(r.orderCount())));
        lines.add(CsvUtil.line("취소 건수", String.valueOf(r.canceledCount)));
        if (period != SalesPeriod.DAY) {
            lines.add(CsvUtil.line("영업일 수", String.valueOf(r.salesDays())));
            lines.add(CsvUtil.line("하루 평균 매출", String.valueOf(r.averagePerDay())));
            lines.add("");
            lines.add(CsvUtil.line("날짜", "주문 건수", "판매 수량(잔)", "매출"));
            for (SalesReport.DayLine d : r.dayLines) {
                lines.add(CsvUtil.line(CsvUtil.text(d.date.format(dayFmt)), String.valueOf(d.orderCount),
                        String.valueOf(d.qty), String.valueOf(d.amount)));
            }
        }
        lines.add("");
        lines.add(CsvUtil.line("시간대", "주문 건수", "판매 수량(잔)", "매출", "주문 비중(%)"));
        int hourTotal = r.hourOrderTotal();
        for (SalesReport.HourLine h : r.hourLines) {
            lines.add(CsvUtil.line(h.label(), String.valueOf(h.orderCount), String.valueOf(h.qty), String.valueOf(h.amount),
                    String.format("%.1f", hourTotal == 0 ? 0.0 : h.orderCount * 100.0 / hourTotal)));
        }
        lines.add("");
        lines.add(CsvUtil.line("메뉴", "판매 수량(잔)", "매출"));
        for (SalesReport.MenuLine m : r.menuLines) {
            lines.add(CsvUtil.line(m.menuName, String.valueOf(m.qty), String.valueOf(m.amount)));
        }
        lines.add("");
        lines.add(CsvUtil.line("기간 중 공지"));
        addNoticeLines(lines, notices(r.from, r.to));
        lines.add("");
        lines.add(CsvUtil.line("대기번호", "주문 시각", "학번", "이름", "주문 내용", "금액", "상태"));
        for (Order o : r.orders) {
            lines.add(CsvUtil.line(String.valueOf(o.displayNo()), CsvUtil.text(timeFmt.format(new Date(o.time))), CsvUtil.text(o.memberId),
                    o.memberName, o.summary(), String.valueOf(o.total()), o.status.label));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
        log.accept(period.label + " 매출 통계 CSV 저장: " + period.describe(start) + " → " + file.getFileName());
    }
}
