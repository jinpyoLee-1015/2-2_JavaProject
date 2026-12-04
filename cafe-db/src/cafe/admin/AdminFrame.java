package cafe.admin;
import cafe.common.*;
import cafe.common.MenuItem;
import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.net.*;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
/** 관리자 화면: 서버 시작/중지, 주문 처리, 메뉴·재고 관리, 회원 목록, 로그 */
public class AdminFrame extends JFrame {
    private final DataStore store;
    private final CafeServer server;
    private final JTextField portField = new JTextField(String.valueOf(Protocol.DEFAULT_PORT), 5);
    private final JButton serverBtn = new JButton("서버 시작");
    private final JTextField noticeField = new JTextField(40);
    private final JButton noticeBtn = new JButton("공지 보내기");

    // 공지 탭: 최근 공지 20개 또는 날짜를 골라 그날 올린 공지를 본다
    private static final int NOTICE_RECENT = 20;
    private static final String NOTICE_RECENT_ITEM = "최근 공지 " + NOTICE_RECENT + "개";
    private final JComboBox<Object> noticeViewBox = new JComboBox<>();   // NOTICE_RECENT_ITEM 또는 LocalDate
    private final DefaultTableModel noticeModel = readOnlyModel("번호", "날짜", "시각", "내용");
    private final List<Notice> noticeRows = new ArrayList<>();          // 표의 각 행에 해당하는 공지
    private final JTextArea noticeDetail = new JTextArea(4, 40);
    private final JLabel noticeSummary = new JLabel(" ");
    private Map<LocalDate, Integer> noticeCounts = new HashMap<>();
    private boolean updatingNoticeView;
    private final JLabel serverStatus = new JLabel("● 서버 중지됨");
    private final JLabel addressLabel = new JLabel(" ");
    private final JLabel clientLabel = new JLabel("접속자 0명");
    private final DefaultTableModel orderModel = readOnlyModel("대기번호", "회원", "주문 내용", "금액", "상태", "주문 시각");
    private final JTable orderTable = new JTable(orderModel);
    private final TableRowSorter<DefaultTableModel> orderSorter = new TableRowSorter<>(orderModel);
    private final JTextField orderSearchField = new JTextField(20);
    private final JComboBox<String> orderStatusBox = new JComboBox<>();
    private final JLabel orderCount = new JLabel(" ");
    // 표의 각 행에 해당하는 주문 고유번호 (표에는 당일 대기번호를 보여 주고, 상태 변경·취소는 이 번호로 한다)
    private final List<Integer> orderRowNos = new ArrayList<>();
    // 표의 각 행의 요청사항 모음 (없으면 빈 문자열). 요청사항이 있는 주문은 살구색으로 강조한다
    private final List<String> orderRowRequests = new ArrayList<>();
    /** 주문 표 각 행의 주문 (주문 내용 칸을 메뉴별 한 줄씩, 옵션은 색으로 보여 줄 때 사용) */
    private final List<Order> orderRowOrders = new ArrayList<>();
    private static final Color REQUEST_BG = new Color(255, 234, 210);   // 살구색 (접수 대기의 노란색과 구분)
    private final JCheckBox showFinished = new JCheckBox("수령 완료/취소 주문도 표시");
    private final JCheckBox orderSoundEnabled = new JCheckBox("새 주문 알림음", true);
    private final Set<Integer> knownOrderNumbers = new HashSet<>();
    private final DefaultTableModel menuModel = readOnlyModel("ID", "카테고리", "메뉴", "가격", "재고", "상태");
    private final JTable menuTable = new JTable(menuModel);
    private final JLabel lowStockBanner = new JLabel(" ");   // 메뉴·재고 탭 위쪽 재고 부족 경고
    private final JTabbedPane mainTabs = new JTabbedPane();
    private static final int TAB_MENU = 1;                    // "메뉴 · 재고" 탭 위치
    private final DefaultTableModel memberModel = readOnlyModel("학번", "이름", "이메일");
    private final JLabel memberCount = new JLabel(" ");
    private final JTextField memberSearchField = new JTextField(18);
    private final TableRowSorter<DefaultTableModel> memberSorter = new TableRowSorter<>(memberModel);
    // 매출 통계 탭
    private static final DateTimeFormatter STATS_DAY_FMT = DateTimeFormatter.ofPattern("MM월 dd일 (E)", Locale.KOREAN);
    private final JComboBox<SalesPeriod> statsPeriodBox = new JComboBox<>(SalesPeriod.values());   // 일별 / 주별 / 월별
    private final JComboBox<LocalDate> statsDateBox = new JComboBox<>();                          // 기간 시작 날짜
    private final DefaultTableModel statsDayModel = readOnlyModel("날짜", "주문 건수", "판매 수량", "매출");
    private final DefaultTableModel statsHourModel = readOnlyModel("시간대", "주문 건수", "판매 수량", "매출", "주문 비중");
    private static final int STATS_TAB_DAY = 0, STATS_TAB_HOUR = 1, STATS_TAB_ORDERS = 2;   // 아래쪽 탭 순서
    private final JTabbedPane statsBottomTabs = new JTabbedPane();
    private final JLabel statsSummary = new JLabel(" ");
    private final DefaultTableModel statsMenuModel = readOnlyModel("메뉴", "판매 수량", "매출");
    private final DefaultTableModel statsOrderModel = readOnlyModel("대기번호", "주문 시각", "회원", "주문 내용", "금액", "상태");
    private final SimpleDateFormat statsTimeFmt = new SimpleDateFormat("MM월 dd일 HH시 mm분");
    private boolean updatingStatsDates;
    private final JTextArea logArea = new JTextArea();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("MM-dd HH:mm");
    private final SimpleDateFormat logFmt = new SimpleDateFormat("HH:mm:ss");
    public AdminFrame(DataStore store) {
        super("카페 관리자 (서버 내장)");
        this.store = store;
        this.server = new CafeServer(store);
        for (Order order : store.ordersSnapshot()) knownOrderNumbers.add(order.no);
        server.setLog(this::appendLog);
        store.setLog(this::appendLog);
        server.setOnClientsChanged(() -> SwingUtilities.invokeLater(this::updateClientLabel));
        store.addListener(new DataStore.Listener() {
            @Override public void menuChanged() { SwingUtilities.invokeLater(AdminFrame.this::refreshMenu); }
            @Override public void orderChanged(Order o) {
                SwingUtilities.invokeLater(() -> {
                    refreshOrders();
                    notifyNewOrder(o);
                    refreshStatsIfToday();
                });
            }
            @Override public void membersChanged() { SwingUtilities.invokeLater(AdminFrame.this::refreshMembers); }
            @Override public void lowStock(List<MenuItem> items) {
                SwingUtilities.invokeLater(() -> {
                    for (MenuItem m : items) {
                        appendLog("[재고 부족] " + m.name + " 남은 재고 " + m.stock + "개" + (m.stock <= 0 ? " (품절)" : ""));
                    }
                    refreshMenu();   // 배너·탭 제목 갱신 (주문벨은 주문 알림에서 이미 울림)
                });
            }
        });
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { onClose(); }
        });
        setLayout(new BorderLayout(0, 0));
        add(buildTopBar(), BorderLayout.NORTH);
        JTabbedPane tabs = mainTabs;
        tabs.addTab("주문 관리", buildOrderTab());
        tabs.addTab("메뉴 · 재고", buildMenuTab());
        tabs.addTab("회원", buildMemberTab());
        tabs.addTab("매출 통계", buildStatsTab());
        tabs.addTab("공지", buildNoticeTab());
        tabs.addTab("서버 로그", buildLogTab());
        add(tabs, BorderLayout.CENTER);
        refreshOrders();
        refreshMenu();
        refreshMembers();
        refreshStats();
        refreshNoticeTab();
        appendLog("데이터베이스: " + store.getDbInfo());
        setSize(1000, 640);
        setLocationRelativeTo(null);
    }
    // ---------------------------------------------------------------- 상단 서버 바
    private JComponent buildTopBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        bar.add(new JLabel("포트"));
        bar.add(portField);
        bar.add(serverBtn);
        serverStatus.setForeground(Color.GRAY);
        bar.add(serverStatus);
        bar.add(addressLabel);
        bar.add(clientLabel);
        serverBtn.addActionListener(e -> toggleServer());
        // 공지 보내기 줄 (로그인한 모든 회원에게 PUSH)
        JPanel noticeBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        noticeBar.add(new JLabel("공지"));
        noticeBar.add(noticeField);
        noticeBar.add(noticeBtn);
        JButton orderLimitNoticeBtn = new JButton("주문 제한 알림 보내기");
        noticeBar.add(orderLimitNoticeBtn);
        orderLimitNoticeBtn.addActionListener(e -> sendOrderLimitNotice());
        noticeBtn.addActionListener(e -> sendNotice());
        noticeField.addActionListener(e -> sendNotice());   // 입력칸에서 Enter 로도 전송
        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY));
        top.add(bar, BorderLayout.NORTH);
        top.add(noticeBar, BorderLayout.SOUTH);
        return top;
    }
    /** 입력한 공지를 접속 중인 회원에게 전송 */
    private void sendNotice() {
        publishNotice(noticeField.getText());
    }

    private void sendOrderLimitNotice() {
        String reason = noticeField.getText().trim();
        if (reason.isEmpty()) {
            JOptionPane.showMessageDialog(this, "공지 입력칸에 주문 제한 사유를 입력해 주세요.",
                    "주문 제한 알림", JOptionPane.WARNING_MESSAGE);
            noticeField.requestFocusInWindow();
            return;
        }
        publishNotice("[주문 제한 안내] " + reason);
    }

    private void publishNotice(String message) {
        String err = server.sendNotice(message);
        if (err != null) {
            JOptionPane.showMessageDialog(this, err, "공지", JOptionPane.WARNING_MESSAGE);
            return;
        }
        noticeField.setText("");
        refreshNoticeTab();   // 공지 탭에 방금 올린 공지 반영
    }

    // ---------------------------------------------------------------- 공지 탭
    // 최근 공지 20개를 보여 주고, 날짜를 고르면 그날 올린 공지를 모두 보여 준다. 행을 누르면 아래에 전체 내용.

    private JComponent buildNoticeTab() {
        DateTimeFormatter dayFmt = DateTimeFormatter.ofPattern("yyyy년 MM월 dd일 (E)", Locale.KOREAN);
        noticeViewBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                if (value instanceof LocalDate) {
                    LocalDate d = (LocalDate) value;
                    setText(d.format(dayFmt) + "  - " + noticeCounts.getOrDefault(d, 0) + "건"
                            + (d.equals(LocalDate.now()) ? " (오늘)" : ""));
                }
                return this;
            }
        });
        noticeViewBox.addActionListener(e -> { if (!updatingNoticeView) showNotices(); });
        JButton refresh = new JButton("새로고침");
        JButton export = new JButton("공지 CSV 저장");
        JButton reset = new JButton("공지 초기화");
        reset.setForeground(new Color(170, 30, 30));
        refresh.addActionListener(e -> refreshNoticeTab());
        export.addActionListener(e -> exportNoticeCsv());
        reset.addActionListener(e -> resetNotices());
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        top.add(new JLabel("보기"));
        top.add(noticeViewBox);
        top.add(refresh);
        top.add(export);
        top.add(Box.createHorizontalStrut(24));
        top.add(reset);
        noticeSummary.setFont(noticeSummary.getFont().deriveFont(Font.BOLD));
        noticeSummary.setBorder(BorderFactory.createEmptyBorder(0, 12, 6, 12));
        JPanel north = new JPanel(new BorderLayout());
        north.add(top, BorderLayout.NORTH);
        north.add(noticeSummary, BorderLayout.SOUTH);

        JTable table = new JTable(noticeModel);
        table.setRowHeight(26);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        int[] w = { 60, 150, 70, 640 };
        for (int i = 0; i < w.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
        table.getSelectionModel().addListSelectionListener(e -> {
            int r = table.getSelectedRow();
            if (r < 0 || r >= noticeRows.size()) { noticeDetail.setText(""); return; }
            Notice n = noticeRows.get(table.convertRowIndexToModel(r));
            noticeDetail.setText("[" + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREAN).format(new Date(n.time))
                    + "]  공지 #" + n.no + "\n\n" + n.content);
            noticeDetail.setCaretPosition(0);
        });
        noticeDetail.setEditable(false);
        noticeDetail.setLineWrap(true);
        noticeDetail.setWrapStyleWord(true);
        noticeDetail.setText("표에서 공지를 누르면 전체 내용이 여기에 보입니다.");
        JScrollPane detail = new JScrollPane(noticeDetail);
        detail.setBorder(BorderFactory.createTitledBorder("선택한 공지"));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), detail);
        split.setResizeWeight(0.75);
        split.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));

        JPanel p = new JPanel(new BorderLayout());
        p.add(north, BorderLayout.NORTH);
        p.add(split, BorderLayout.CENTER);
        return p;
    }

    /** 공지가 있는 날짜 목록을 다시 읽고, 보고 있던 항목(최근 20개 / 날짜)을 다시 보여 준다 */
    private void refreshNoticeTab() {
        Object keep = noticeViewBox.getSelectedItem();
        noticeCounts = store.noticeDates();
        updatingNoticeView = true;
        noticeViewBox.removeAllItems();
        noticeViewBox.addItem(NOTICE_RECENT_ITEM);
        for (LocalDate d : noticeCounts.keySet()) noticeViewBox.addItem(d);
        noticeViewBox.setSelectedItem(keep instanceof LocalDate && noticeCounts.containsKey(keep) ? keep : NOTICE_RECENT_ITEM);
        updatingNoticeView = false;
        showNotices();
    }

    private void showNotices() {
        Object v = noticeViewBox.getSelectedItem();
        List<Notice> list;
        if (v instanceof LocalDate) {
            LocalDate d = (LocalDate) v;
            list = store.notices(d, d);
            noticeSummary.setText(d.format(DateTimeFormatter.ofPattern("yyyy년 MM월 dd일 (E)", Locale.KOREAN))
                    + " 공지 " + list.size() + "건 (올린 순서)");
        } else {
            list = store.recentNotices(NOTICE_RECENT);
            noticeSummary.setText("최근 공지 " + list.size() + "건 (최신 순)   ·   공지를 올린 날: "
                    + noticeCounts.size() + "일, 전체 " + noticeCounts.values().stream().mapToInt(Integer::intValue).sum() + "건");
        }
        noticeRows.clear();
        noticeRows.addAll(list);
        noticeModel.setRowCount(0);
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd (E)", Locale.KOREAN);
        SimpleDateFormat time = new SimpleDateFormat("HH:mm");
        for (Notice n : list) {
            Date d = new Date(n.time);
            noticeModel.addRow(new Object[] { n.no, day.format(d), time.format(d), n.content });
        }
        noticeDetail.setText(list.isEmpty() ? "등록된 공지가 없습니다." : "표에서 공지를 누르면 전체 내용이 여기에 보입니다.");
    }

    /**
     * 공지 초기화 (매일 오픈 때): 저장된 공지를 모두 지우고 회원 화면 공지칸도 비운다.
     * 지우기 전에 전체 공지를 CSV 로 보관할 수 있게 먼저 물어본다.
     */
    private void resetNotices() {
        int total = noticeCounts.values().stream().mapToInt(Integer::intValue).sum();
        if (total == 0) {
            JOptionPane.showMessageDialog(this, "지울 공지가 없습니다.", "공지 초기화", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Object[] options = { "CSV 저장 후 초기화", "저장 없이 초기화", "취소" };
        int choice = JOptionPane.showOptionDialog(this,
                "저장된 공지 " + total + "건을 모두 삭제합니다. 되돌릴 수 없습니다.\n"
                        + "회원 화면의 공지칸도 비워지고, 공지 번호는 1번부터 다시 시작합니다.\n\n"
                        + "지우기 전에 전체 공지를 CSV 로 보관할까요?",
                "공지 초기화", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
        if (choice == 0) {
            JFileChooser fc = new JFileChooser();
            fc.setSelectedFile(new File("공지_보관_" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".csv"));
            if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;   // 저장을 취소하면 초기화도 안 함
            try {
                store.exportNoticesCsv(null, 0, fc.getSelectedFile().toPath());   // 전체 공지 보관
            } catch (Exception e) {
                JOptionPane.showMessageDialog(this, "CSV 저장에 실패해서 초기화하지 않았습니다.\n" + e.getMessage(),
                        "오류", JOptionPane.ERROR_MESSAGE);
                return;
            }
        } else if (choice != 1) {
            return;   // 취소 또는 창 닫기
        }
        int n = store.clearNotices();
        if (n < 0) {
            JOptionPane.showMessageDialog(this, "공지를 지우지 못했습니다. (DB 오류)", "오류", JOptionPane.ERROR_MESSAGE);
            return;
        }
        server.noticesCleared();   // 접속 중인 회원 화면 공지칸 비우기
        refreshNoticeTab();
        JOptionPane.showMessageDialog(this, "공지 " + n + "건을 초기화했습니다."
                + (choice == 0 ? "\n보관용 CSV 도 저장했습니다." : ""));
    }

    private void exportNoticeCsv() {
        Object v = noticeViewBox.getSelectedItem();
        LocalDate date = v instanceof LocalDate ? (LocalDate) v : null;
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File(date == null ? "공지_최근" + NOTICE_RECENT + "개.csv"
                : "공지_" + date.format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path p = fc.getSelectedFile().toPath();
        try {
            store.exportNoticesCsv(date, NOTICE_RECENT, p);
            JOptionPane.showMessageDialog(this, "저장했습니다.\n" + p);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "저장 실패: " + e.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }
    private void toggleServer() {
        if (server.isRunning()) {
            server.stop();
            serverBtn.setText("서버 시작");
            portField.setEnabled(true);
            serverStatus.setText("● 서버 중지됨");
            serverStatus.setForeground(Color.GRAY);
            addressLabel.setText(" ");
            updateClientLabel();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
            if (port < 1024 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "포트는 1024~65535 사이의 숫자로 입력해 주세요.");
            return;
        }
        try {
            server.start(port);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "서버를 시작할 수 없습니다.\n(이미 같은 포트를 쓰는 프로그램이 있을 수 있어요)\n" + e.getMessage(),
                    "서버 오류", JOptionPane.ERROR_MESSAGE);
            return;
        }
        serverBtn.setText("서버 중지");
        portField.setEnabled(false);
        serverStatus.setText("● 서버 실행 중");
        serverStatus.setForeground(new Color(0, 140, 60));
        List<String> ips = localAddresses();
        String addr = ips.isEmpty() ? "(IP를 찾지 못했습니다 - 와이파이 연결을 확인하세요)" : String.join("  /  ", ips);
        addressLabel.setText("회원 프로그램에 입력할 주소 ▶ " + addr + "  (포트 " + port + ")");
        updateClientLabel();
    }
    private void updateClientLabel() { clientLabel.setText("  접속자 " + server.loggedInCount() + "명"); }
    /** 이 노트북의 사설 IPv4 주소 목록 (와이파이/핫스팟에서 회원 프로그램이 접속할 주소) */
    static List<String> localAddresses() {
        List<String> list = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLinkLocalAddress()) list.add(a.getHostAddress());
                }
            }
        } catch (SocketException ignored) {}
        return list;
    }
    // ---------------------------------------------------------------- 주문 탭
    private JComponent buildOrderTab() {
        orderTable.setRowHeight(26);
        orderTable.setRowSorter(orderSorter);
        orderSorter.setSortsOnUpdates(true);
        orderTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        orderTable.getTableHeader().setReorderingAllowed(false);
        int[] w = { 70, 140, 380, 80, 90, 110 };
        for (int i = 0; i < w.length; i++) orderTable.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
        orderTable.getColumnModel().getColumn(4).setCellRenderer(new StatusRenderer());
        // 요청사항이 있는 주문은 상태 칸을 뺀 나머지 칸을 살구색으로, 마우스를 올리면 요청사항을 보여 준다
        orderTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
                super.getTableCellRendererComponent(t, v, sel, foc, r, c);
                int m = t.convertRowIndexToModel(r);
                String req = m < orderRowRequests.size() ? orderRowRequests.get(m) : "";
                if (!sel) {
                    setBackground(req.isEmpty() ? t.getBackground() : REQUEST_BG);
                    setForeground(t.getForeground());
                }
                setToolTipText(req.isEmpty() ? null : "요청사항 - " + req);
                setHorizontalAlignment(c == 3 ? RIGHT : LEFT);
                return this;
            }
        });
        // 주문 내용 칸: 메뉴마다 한 줄씩, 추가 옵션은 파란색, 요청사항은 빨간 굵은 글씨 (행 높이는 메뉴 수만큼 늘어난다)
        orderTable.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
                super.getTableCellRendererComponent(t, v, sel, foc, r, c);
                int m = t.convertRowIndexToModel(r);
                Order o = m < orderRowOrders.size() ? orderRowOrders.get(m) : null;
                String req = m < orderRowRequests.size() ? orderRowRequests.get(m) : "";
                if (!sel) {
                    setBackground(req.isEmpty() ? t.getBackground() : REQUEST_BG);
                    setForeground(t.getForeground());
                }
                setVerticalAlignment(TOP);
                setToolTipText(req.isEmpty() ? null : "요청사항 - " + req);
                if (o == null) return this;
                setText(orderItemsHtml(o, sel));
                int lines = Math.max(1, o.items.size());
                int h = Math.max(26, lines * (getFontMetrics(getFont()).getHeight() + 2) + 8);
                if (t.getRowHeight(r) != h) t.setRowHeight(r, h);
                return this;
            }
        });
        JButton start = new JButton("제조 시작");
        JButton ready = new JButton("제조 완료 (수령 가능 알림)");
        JButton done = new JButton("수령 완료");
        JButton cancel = new JButton("주문 취소");
        JButton export = new JButton("주문 내역 CSV 저장");
        start.addActionListener(e -> changeStatus(Status.MAKING));
        ready.addActionListener(e -> changeStatus(Status.READY));
        done.addActionListener(e -> changeStatus(Status.DONE));
        cancel.addActionListener(e -> {
            int row = selectedOrderRow();
            if (row < 0) return;
            int no = orderRowNos.get(row);
            if (JOptionPane.showConfirmDialog(this, "대기번호 " + orderModel.getValueAt(row, 0)
                    + "번 주문을 취소할까요? (재고가 복구됩니다)", "주문 취소",
                    JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            String err = store.cancelOrder(no, null);
            if (err != null) JOptionPane.showMessageDialog(this, err);
        });
        export.addActionListener(e -> exportCsv());
        showFinished.addActionListener(e -> {
            int index = orderStatusBox.getSelectedIndex();
            if (!showFinished.isSelected() && index > 0 && Status.values()[index - 1].isFinished()) {
                orderStatusBox.setSelectedIndex(0);
            }
            refreshOrders();
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        buttons.add(start);
        buttons.add(ready);
        buttons.add(done);
        buttons.add(cancel);
        buttons.add(Box.createHorizontalStrut(16));
        buttons.add(showFinished);
        buttons.add(orderSoundEnabled);
        buttons.add(export);
        orderStatusBox.addItem("전체 상태");
        for (Status status : Status.values()) orderStatusBox.addItem(status.label);
        JButton search = new JButton("검색");
        JButton reset = new JButton("초기화");
        search.addActionListener(e -> searchOrders());
        orderSearchField.addActionListener(e -> searchOrders());
        orderStatusBox.addActionListener(e -> {
            int index = orderStatusBox.getSelectedIndex();
            if (index > 0 && Status.values()[index - 1].isFinished() && !showFinished.isSelected()) {
                showFinished.setSelected(true);
                refreshOrders();
            }
            searchOrders();
        });
        reset.addActionListener(e -> {
            orderSearchField.setText("");
            orderStatusBox.setSelectedIndex(0);
            searchOrders();
        });
        JPanel searchPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        searchPanel.add(new JLabel("대기번호 / 학번 / 이름 / 메뉴"));
        searchPanel.add(orderSearchField);
        searchPanel.add(search);
        searchPanel.add(orderStatusBox);
        searchPanel.add(reset);
        JLabel legend = new JLabel("  요청사항 있는 주문  ");   // 색 안내
        legend.setOpaque(true);
        legend.setBackground(REQUEST_BG);
        legend.setBorder(BorderFactory.createLineBorder(new Color(230, 200, 170)));
        searchPanel.add(Box.createHorizontalStrut(12));
        searchPanel.add(legend);
        JPanel north = new JPanel(new BorderLayout());
        north.add(buttons, BorderLayout.NORTH);
        north.add(searchPanel, BorderLayout.SOUTH);
        JPanel p = new JPanel(new BorderLayout());
        p.add(north, BorderLayout.NORTH);
        p.add(new JScrollPane(orderTable), BorderLayout.CENTER);
        p.add(orderCount, BorderLayout.SOUTH);
        return p;
    }
    private void searchOrders() {
        String keyword = orderSearchField.getText().trim().toLowerCase(Locale.ROOT);
        String status = (String) orderStatusBox.getSelectedItem();
        orderSorter.setRowFilter(new RowFilter<DefaultTableModel, Integer>() {
            @Override public boolean include(Entry<? extends DefaultTableModel, ? extends Integer> entry) {
                boolean matches = keyword.isEmpty();
                for (int col = 0; col < 3; col++) {
                    if (entry.getStringValue(col).toLowerCase(Locale.ROOT).contains(keyword)) matches = true;
                }
                return matches && (status == null || status.equals("전체 상태") || status.equals(entry.getStringValue(4)));
            }
        });
        updateOrderCount();
    }
    private void updateOrderCount() {
        orderCount.setText("  검색 결과 " + orderSorter.getViewRowCount() + "건 / 조회 대상 " + orderModel.getRowCount() + "건");
    }
    private void notifyNewOrder(Order order) {
        if (order.status != Status.WAITING || !knownOrderNumbers.add(order.no)) return;
        appendLog("새 주문 접수 대기번호 " + order.displayNo() + "번 - " + order.memberName);
        if (orderSoundEnabled.isSelected()) playOrderBell();
    }
    // WAV 파일 없이 코드로 부드러운 2음 카페 주문벨 생성
    private void playOrderBell() {
        Thread audioThread = new Thread(() -> {
            SourceDataLine line = null;
            try {
                final int sampleRate = 44100;
                AudioFormat format = new AudioFormat(sampleRate, 16, 1, true, false);
                line = AudioSystem.getSourceDataLine(format);
                line.open(format);
                line.start();
                double duration = 1.25;
                int samples = (int) (duration * sampleRate);
                byte[] pcm = new byte[samples * 2];
                double[] noteStarts = {0.0, 0.34};
                double[] fundamentals = {880.0, 659.25};
                for (int i = 0; i < samples; i++) {
                    double t = i / (double) sampleRate;
                    double sum = 0.0;
                    for (int n = 0; n < noteStarts.length; n++) {
                        double elapsed = t - noteStarts[n];
                        if (elapsed < 0) continue;
                        double attack = Math.min(1.0, elapsed / 0.015);
                        double fade = Math.exp(-4.7 * elapsed);
                        double f = fundamentals[n];
                        double fundamental = Math.sin(2 * Math.PI * f * elapsed);
                        double overtone = 0.22 * Math.sin(2 * Math.PI * f * 2 * elapsed);
                        double sparkle = 0.08 * Math.sin(2 * Math.PI * f * 3 * elapsed);
                        sum += attack * fade * (fundamental + overtone + sparkle);
                    }
                    sum = Math.max(-1.0, Math.min(1.0, sum * 0.44));
                    short value = (short) (sum * 32767);
                    pcm[2 * i] = (byte) (value & 0xff);
                    pcm[2 * i + 1] = (byte) ((value >>> 8) & 0xff);
                }
                int offset = 0;
                while (offset < pcm.length) {
                    offset += line.write(pcm, offset, pcm.length - offset);
                }
                line.drain();
            } catch (Exception ex) {
                appendLog("주문벨 재생 실패: " + ex.getMessage());
            } finally {
                if (line != null) {
                    line.stop();
                    line.close();
                }
            }
        }, "cafe-order-bell");
        audioThread.setDaemon(true);
        audioThread.start();
    }
    /** 선택한 주문의 표 행 번호 (선택 안 했으면 안내 후 -1) */
    private int selectedOrderRow() {
        int row = orderTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "표에서 주문을 먼저 선택해 주세요.");
            return -1;
        }
        return orderTable.convertRowIndexToModel(row);
    }
    /** 선택한 주문의 고유번호 (선택 안 했으면 -1) */
    private int selectedOrderNo() {
        int row = selectedOrderRow();
        return row < 0 ? -1 : orderRowNos.get(row);
    }
    private void changeStatus(Status next) {
        int no = selectedOrderNo();
        if (no < 0) return;
        String err = store.setStatus(no, next);
        if (err != null) JOptionPane.showMessageDialog(this, err);
    }
    private void exportCsv() {
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("주문내역_" + new SimpleDateFormat("yyyyMMdd_HHmm").format(new Date()) + ".csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path p = fc.getSelectedFile().toPath();
        try {
            store.exportOrdersCsv(p);
            JOptionPane.showMessageDialog(this, "저장했습니다.\n" + p);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "저장 실패: " + e.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }
    private void refreshOrders() {
        int keepNo = -1;
        int sel = orderTable.getSelectedRow();
        if (sel >= 0) keepNo = orderRowNos.get(orderTable.convertRowIndexToModel(sel));
        orderModel.setRowCount(0);
        orderRowNos.clear();
        orderRowRequests.clear();
        orderRowOrders.clear();
        for (Order o : store.ordersSnapshot()) {
            if (!showFinished.isSelected() && o.status.isFinished()) continue;
            orderRowNos.add(o.no);
            orderRowOrders.add(o);
            List<String> reqs = new ArrayList<>();
            for (OrderItem it : o.items) if (!it.request.isEmpty()) reqs.add(it.name + ": " + it.request);
            orderRowRequests.add(String.join(" / ", reqs));
            orderModel.addRow(new Object[] { o.displayNo(), o.memberName + " (" + o.memberId + ")", o.summary(),
                    UiUtil.won(o.total()), o.status.label, timeFmt.format(new Date(o.time)) });
        }
        if (keepNo >= 0) {
            int i = orderRowNos.indexOf(keepNo);
            if (i >= 0) {
                int v = orderTable.convertRowIndexToView(i);
                if (v >= 0) orderTable.setRowSelectionInterval(v, v);
            }
        }
        updateOrderCount();
    }
    /**
     * 주문 내용 HTML: 메뉴마다 한 줄
     *   아메리카노 x2  [라지] [샷 +2]  요청: 빨대 X
     * 추가 옵션(라지·샷)은 파란색, 요청사항은 빨간 굵은 글씨. 선택된 행은 글자색을 그대로 둔다.
     */
    private static String orderItemsHtml(Order o, boolean selected) {
        String blue = selected ? "" : " color='#1a5fb4'";
        String red = selected ? "" : " color='#c01c28'";
        StringBuilder sb = new StringBuilder("<html>");
        for (int i = 0; i < o.items.size(); i++) {
            OrderItem it = o.items.get(i);
            if (i > 0) sb.append("<br>");
            sb.append("<b>").append(html(it.name)).append("</b> x").append(it.qty);
            List<String> opts = new ArrayList<>();
            if (Protocol.SIZE_LARGE.equals(it.size)) opts.add("[" + Protocol.SIZE_LARGE + "]");
            if (it.shots > 0) opts.add("[샷 +" + it.shots + "]");
            if (!opts.isEmpty()) sb.append("&nbsp;&nbsp;<font").append(blue).append(">").append(String.join(" ", opts)).append("</font>");
            if (!it.request.isEmpty()) {
                sb.append("&nbsp;&nbsp;<font").append(red).append("><b>요청: ").append(html(it.request)).append("</b></font>");
            }
        }
        return sb.append("</html>").toString();
    }

    private static String html(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** 상태 칸 색상 */
    private static class StatusRenderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
            Component comp = super.getTableCellRendererComponent(t, v, sel, foc, r, c);
            setHorizontalAlignment(CENTER);
            if (!sel) {
                String s = String.valueOf(v);
                if (s.equals(Status.WAITING.label)) comp.setBackground(new Color(255, 245, 200));
                else if (s.equals(Status.MAKING.label)) comp.setBackground(new Color(205, 230, 255));
                else if (s.equals(Status.READY.label)) comp.setBackground(new Color(200, 245, 210));
                else comp.setBackground(new Color(235, 235, 235));
                comp.setForeground(Color.BLACK);
            }
            return comp;
        }
    }
    // ---------------------------------------------------------------- 메뉴 · 재고 탭
    private JComponent buildMenuTab() {
        menuTable.setRowHeight(26);
        menuTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        menuTable.getTableHeader().setReorderingAllowed(false);
        menuTable.getColumnModel().getColumn(0).setMaxWidth(50);
        JButton add = new JButton("메뉴 추가");
        JButton edit = new JButton("메뉴 수정");
        JButton del = new JButton("메뉴 삭제");
        JButton stock = new JButton("재고 수정");
        JButton sold = new JButton("품절 처리 / 해제");
        JButton history = new JButton("재고 변동 기록");
        JButton fresh = new JButton("신메뉴 표시 / 해제");
        fresh.setToolTipText("회원 화면에서 메뉴 이름 앞에 [NEW]를 붙이고 위쪽 안내줄에 신메뉴로 소개합니다");
        fresh.addActionListener(e -> {
            MenuItem cur = selectedMenu();
            if (cur == null) return;
            store.setNewMenu(cur.id, !cur.isNew);
        });
        JButton best = new JButton("인기 BEST 표시 / 해제");
        best.setToolTipText("회원 화면에서 메뉴 이름 앞에 [BEST]를 붙이고 위쪽 안내줄에 인기 메뉴로 소개합니다");
        best.addActionListener(e -> {
            MenuItem cur = selectedMenu();
            if (cur == null) return;
            store.setBestMenu(cur.id, !cur.isBest);
        });
        history.addActionListener(e -> showStockLogDialog());
        add.addActionListener(e -> {
            MenuItem m = menuDialog(null);
            if (m != null) store.addMenu(m.category, m.name, m.price, m.stock);
        });
        edit.addActionListener(e -> {
            MenuItem cur = selectedMenu();
            if (cur == null) return;
            MenuItem m = menuDialog(cur);
            if (m != null) store.updateMenu(cur.id, m.category, m.name, m.price, m.stock);
        });
        del.addActionListener(e -> {
            MenuItem cur = selectedMenu();
            if (cur == null) return;
            if (JOptionPane.showConfirmDialog(this, "'" + cur.name + "' 메뉴를 삭제할까요?", "메뉴 삭제",
                    JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) store.deleteMenu(cur.id);
        });
        stock.addActionListener(e -> {
            MenuItem cur = selectedMenu();
            if (cur == null) return;
            String s = JOptionPane.showInputDialog(this, "'" + cur.name + "' 재고 수량 (현재 " + cur.stock + "개)", cur.stock);
            if (s == null) return;
            try {
                int v = Integer.parseInt(s.trim());
                if (v < 0) throw new NumberFormatException();
                store.setStock(cur.id, v);
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(this, "0 이상의 숫자를 입력해 주세요.");
            }
        });
        sold.addActionListener(e -> {
            MenuItem cur = selectedMenu();
            if (cur == null) return;
            store.setManualSoldOut(cur.id, !cur.manualSoldOut);
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        for (JButton b : new JButton[] { add, edit, del, stock, sold, best, fresh }) buttons.add(b);
        buttons.add(Box.createHorizontalStrut(16));
        buttons.add(history);
        // 재고 부족 경고줄 (부족한 메뉴가 있을 때만 보인다)
        lowStockBanner.setOpaque(true);
        lowStockBanner.setBackground(new Color(255, 235, 235));
        lowStockBanner.setForeground(new Color(170, 30, 30));
        lowStockBanner.setFont(lowStockBanner.getFont().deriveFont(Font.BOLD));
        lowStockBanner.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        lowStockBanner.setVisible(false);
        // 재고 부족 행은 재고·상태 칸을 빨간 글씨로
        DefaultTableCellRenderer lowRenderer = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
                super.getTableCellRendererComponent(t, v, sel, foc, r, c);
                Object st = t.getValueAt(r, 4);
                boolean low = st instanceof Integer && (Integer) st <= DataStore.LOW_STOCK;
                setForeground(sel ? t.getSelectionForeground() : low ? new Color(190, 30, 30) : t.getForeground());
                setFont(getFont().deriveFont(low ? Font.BOLD : Font.PLAIN));
                setHorizontalAlignment(c == 4 ? SwingConstants.RIGHT : SwingConstants.LEFT);
                return this;
            }
        };
        menuTable.getColumnModel().getColumn(4).setCellRenderer(lowRenderer);
        menuTable.getColumnModel().getColumn(5).setCellRenderer(lowRenderer);
        JPanel north = new JPanel(new BorderLayout());
        north.add(buttons, BorderLayout.NORTH);
        north.add(lowStockBanner, BorderLayout.SOUTH);
        JPanel p = new JPanel(new BorderLayout());
        p.add(north, BorderLayout.NORTH);
        p.add(new JScrollPane(menuTable), BorderLayout.CENTER);
        JLabel hint = new JLabel("  재고가 " + DataStore.LOW_STOCK + "개 이하이면 '재고 부족'으로 표시되고, 0이 되면 자동으로 품절 처리됩니다."
                + " 재고가 바뀔 때마다 '재고 변동 기록'에 남습니다.");
        hint.setForeground(Color.GRAY);
        p.add(hint, BorderLayout.SOUTH);
        return p;
    }
    private MenuItem selectedMenu() {
        int row = menuTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "표에서 메뉴를 먼저 선택해 주세요.");
            return null;
        }
        int id = (Integer) menuModel.getValueAt(menuTable.convertRowIndexToModel(row), 0);
        for (MenuItem m : store.menuSnapshot()) if (m.id == id) return m;
        return null;
    }
    private MenuItem menuDialog(MenuItem cur) {
        JComboBox<String> cat = new JComboBox<>(new String[] { "커피", "논커피", "에이드/티", "디저트" });
        cat.setEditable(true);
        JTextField name = new JTextField(14);
        JTextField price = new JTextField(8);
        JTextField stock = new JTextField(8);
        if (cur != null) {
            cat.setSelectedItem(cur.category);
            name.setText(cur.name);
            price.setText(String.valueOf(cur.price));
            stock.setText(String.valueOf(cur.stock));
        } else stock.setText("30");
        JPanel p = new JPanel(new GridLayout(0, 2, 6, 6));
        p.add(new JLabel("카테고리")); p.add(cat);
        p.add(new JLabel("메뉴 이름")); p.add(name);
        p.add(new JLabel("가격(원)")); p.add(price);
        p.add(new JLabel("재고(개)")); p.add(stock);
        while (true) {
            if (JOptionPane.showConfirmDialog(this, p, cur == null ? "메뉴 추가" : "메뉴 수정",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return null;
            try {
                String n = Protocol.clean(name.getText());
                String c = Protocol.clean(String.valueOf(cat.getSelectedItem()));
                int pr = Integer.parseInt(price.getText().trim());
                int st = Integer.parseInt(stock.getText().trim());
                if (n.isEmpty() || c.isEmpty() || pr < 0 || st < 0) throw new NumberFormatException();
                return new MenuItem(cur == null ? 0 : cur.id, c, n, pr, st, cur != null && cur.manualSoldOut);
            } catch (NumberFormatException e) {
                JOptionPane.showMessageDialog(this, "이름/카테고리를 입력하고, 가격과 재고는 0 이상의 숫자로 입력해 주세요.");
            }
        }
    }
    private void refreshMenu() {
        int keepId = -1;
        int sel = menuTable.getSelectedRow();
        if (sel >= 0) keepId = (Integer) menuModel.getValueAt(sel, 0);
        menuModel.setRowCount(0);
        for (MenuItem m : store.menuSnapshot()) {
		String state;
		if (m.manualSoldOut) {
		    state = "품절 (수동)";
		} else if (m.stock <= 0) {
		    state = "품절 (재고 소진)";
		} else if (m.stock <= DataStore.LOW_STOCK) {
		    state = "재고 부족";
		} else {
		    state = "판매 중";
		}
            // 메뉴 이름 앞에 [BEST] / [NEW] 표시 (회원 화면과 같은 표시)
            menuModel.addRow(new Object[] { m.id, m.category, m.badge() + m.name, UiUtil.won(m.price), m.stock, state });
        }
        updateLowStockBanner();
        if (keepId >= 0) {
            for (int i = 0; i < menuModel.getRowCount(); i++) {
                if ((Integer) menuModel.getValueAt(i, 0) == keepId) { menuTable.setRowSelectionInterval(i, i); break; }
            }
        }
    }
    /** 재고 부족 경고줄과 탭 제목 갱신 (수동 품절 메뉴는 일부러 판매를 멈춘 것이므로 제외) */
    private void updateLowStockBanner() {
        List<String> names = new ArrayList<>();
        for (MenuItem m : store.menuSnapshot()) {
            if (m.manualSoldOut || m.stock > DataStore.LOW_STOCK) continue;
            names.add(m.name + " " + (m.stock <= 0 ? "품절" : m.stock + "개"));
        }
        lowStockBanner.setText("재고 부족 " + names.size() + "개 메뉴:  " + String.join("  ·  ", names));
        lowStockBanner.setVisible(!names.isEmpty());
        if (mainTabs.getTabCount() > TAB_MENU) {
            mainTabs.setTitleAt(TAB_MENU, names.isEmpty() ? "메뉴 · 재고" : "메뉴 · 재고 (부족 " + names.size() + ")");
            mainTabs.setForegroundAt(TAB_MENU, names.isEmpty() ? null : new Color(190, 30, 30));
        }
    }

    /** 재고 변동 기록 창: 메뉴를 고르면 그 메뉴만, 최근 300줄 (최신 순). CSV 저장 가능 */
    private void showStockLogDialog() {
        final int limit = 300;
        JDialog d = new JDialog(this, "재고 변동 기록", false);
        JComboBox<Object> menuBox = new JComboBox<>();
        menuBox.addItem("전체 메뉴");
        for (MenuItem m : store.menuSnapshot()) menuBox.addItem(m);
        menuBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                super.getListCellRendererComponent(l, v, i, s, f);
                if (v instanceof MenuItem) setText(((MenuItem) v).name + " (현재 " + ((MenuItem) v).stock + "개)");
                return this;
            }
        });
        MenuItem cur = null;
        int row = menuTable.getSelectedRow();
        if (row >= 0) {   // 메뉴 표에서 고른 메뉴가 있으면 그 메뉴부터 보여 준다
            int id = (Integer) menuModel.getValueAt(menuTable.convertRowIndexToModel(row), 0);
            for (int i = 1; i < menuBox.getItemCount(); i++) {
                if (((MenuItem) menuBox.getItemAt(i)).id == id) cur = (MenuItem) menuBox.getItemAt(i);
            }
        }
        if (cur != null) menuBox.setSelectedItem(cur);
        DefaultTableModel model = readOnlyModel("시각", "메뉴", "사유", "변동", "변동 후 재고", "주문");
        JTable table = new JTable(model);
        table.setRowHeight(24);
        table.getTableHeader().setReorderingAllowed(false);
        int[] w = { 150, 160, 90, 60, 90, 130 };
        for (int i = 0; i < w.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
        DefaultTableCellRenderer changeRenderer = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
                super.getTableCellRendererComponent(t, v, sel, foc, r, c);
                setHorizontalAlignment(SwingConstants.RIGHT);
                String txt = String.valueOf(v);
                if (!sel) setForeground(txt.startsWith("+") ? new Color(30, 120, 50) : txt.startsWith("-") ? new Color(190, 30, 30) : t.getForeground());
                return this;
            }
        };
        table.getColumnModel().getColumn(3).setCellRenderer(changeRenderer);
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        table.getColumnModel().getColumn(4).setCellRenderer(right);
        JLabel summary = new JLabel(" ");
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm:ss");
        Runnable load = () -> {
            Object v = menuBox.getSelectedItem();
            Integer id = v instanceof MenuItem ? ((MenuItem) v).id : null;
            List<StockLog> logs = store.stockLogs(id, limit);
            model.setRowCount(0);
            for (StockLog l : logs) {
                String order = l.orderNo > 0 ? (l.dailyNo > 0 ? "대기번호 " + l.dailyNo + "번" : "주문 #" + l.orderNo) : "";
                model.addRow(new Object[] { fmt.format(new Date(l.time)), l.menuName, l.reason.label, l.changeText(), l.stockAfter, order });
            }
            summary.setText("  " + (id == null ? "전체 메뉴" : ((MenuItem) v).name) + " · 최근 " + logs.size() + "건 (최대 " + limit + "건, 최신 순)");
        };
        menuBox.addActionListener(e -> load.run());
        JButton refresh = new JButton("새로고침");
        refresh.addActionListener(e -> load.run());
        JButton export = new JButton("CSV 저장");
        export.addActionListener(e -> {
            Object v = menuBox.getSelectedItem();
            Integer id = v instanceof MenuItem ? ((MenuItem) v).id : null;
            String title = id == null ? "전체 메뉴" : ((MenuItem) v).name;
            JFileChooser fc = new JFileChooser();
            fc.setSelectedFile(new File("재고기록_" + title.replaceAll("[\\\\/:*?\"<>|\\s]", "") + "_"
                    + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".csv"));
            if (fc.showSaveDialog(d) != JFileChooser.APPROVE_OPTION) return;
            try {
                store.exportStockLogCsv(id, title, limit, fc.getSelectedFile().toPath());
                JOptionPane.showMessageDialog(d, "저장했습니다.\n" + fc.getSelectedFile());
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(d, "저장 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
            }
        });
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        top.add(new JLabel("메뉴"));
        top.add(menuBox);
        top.add(refresh);
        top.add(export);
        JPanel north = new JPanel(new BorderLayout());
        north.add(top, BorderLayout.NORTH);
        north.add(summary, BorderLayout.SOUTH);
        d.setLayout(new BorderLayout());
        d.add(north, BorderLayout.NORTH);
        JScrollPane sp = new JScrollPane(table);
        sp.setBorder(BorderFactory.createEmptyBorder(4, 8, 8, 8));
        d.add(sp, BorderLayout.CENTER);
        load.run();
        d.setSize(760, 520);
        d.setLocationRelativeTo(this);
        d.setVisible(true);
    }

    // ---------------------------------------------------------------- 매출 통계 탭
    // 일별 / 주별 / 월별 중 하나와 기간을 고르면 메뉴별 판매 수량·매출, 날짜별 매출, 주문 목록을 보여 주고 CSV 로 내보낸다.
    private SalesPeriod statsPeriod() {
        SalesPeriod p = (SalesPeriod) statsPeriodBox.getSelectedItem();
        return p == null ? SalesPeriod.DAY : p;
    }
    private JComponent buildStatsTab() {
        statsDateBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                if (value instanceof LocalDate) {
                    LocalDate d = (LocalDate) value;
                    SalesPeriod p = statsPeriod();
                    setText(p.describe(d) + (p.contains(d, LocalDate.now()) ? "  - " + p.currentTag() : ""));
                }
                return this;
            }
        });
        statsDateBox.addActionListener(e -> { if (!updatingStatsDates) showStats(); });
        statsPeriodBox.addActionListener(e -> {
            refreshStats();   // 보던 날짜가 들어 있는 주·달로 바뀐다
            // 주별·월별은 날짜별 매출 표를, 일별은 주문 목록을 먼저 보여 준다
            statsBottomTabs.setSelectedIndex(statsPeriod() == SalesPeriod.DAY ? STATS_TAB_ORDERS : STATS_TAB_DAY);
        });
        JButton refresh = new JButton("새로고침");
        JButton export = new JButton("매출 통계 CSV 저장");
        refresh.addActionListener(e -> refreshStats());
        export.addActionListener(e -> exportStatsCsv());
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        top.add(new JLabel("보기"));
        top.add(statsPeriodBox);
        top.add(new JLabel("기간"));
        top.add(statsDateBox);
        top.add(refresh);
        top.add(export);
        statsSummary.setFont(statsSummary.getFont().deriveFont(Font.BOLD, statsSummary.getFont().getSize2D() + 1f));
        statsSummary.setBorder(BorderFactory.createEmptyBorder(0, 12, 8, 12));
        JPanel north = new JPanel(new BorderLayout());
        north.add(top, BorderLayout.NORTH);
        north.add(statsSummary, BorderLayout.SOUTH);
        JTable menuTable = new JTable(statsMenuModel);
        JTable dayTable = new JTable(statsDayModel);
        JTable hourTable = new JTable(statsHourModel);
        JTable orderTable = new JTable(statsOrderModel);
        int[][] widths = { { 260, 100, 120 }, { 200, 100, 100, 120 }, { 150, 90, 90, 120, 360 }, { 70, 150, 140, 380, 90, 80 } };
        JTable[] tables = { menuTable, dayTable, hourTable, orderTable };
        for (int t = 0; t < tables.length; t++) {
            tables[t].setRowHeight(26);
            tables[t].getTableHeader().setReorderingAllowed(false);
            for (int i = 0; i < widths[t].length; i++) tables[t].getColumnModel().getColumn(i).setPreferredWidth(widths[t][i]);
        }
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        menuTable.getColumnModel().getColumn(1).setCellRenderer(right);
        menuTable.getColumnModel().getColumn(2).setCellRenderer(right);
        for (int i = 1; i <= 3; i++) dayTable.getColumnModel().getColumn(i).setCellRenderer(right);
        for (int i = 1; i <= 3; i++) hourTable.getColumnModel().getColumn(i).setCellRenderer(right);
        hourTable.getColumnModel().getColumn(4).setCellRenderer(new ShareBarRenderer());
        orderTable.getColumnModel().getColumn(4).setCellRenderer(right);
        JScrollPane menuScroll = new JScrollPane(menuTable);
        menuScroll.setBorder(BorderFactory.createTitledBorder("메뉴별 판매"));
        statsBottomTabs.addTab("날짜별 매출", new JScrollPane(dayTable));         // STATS_TAB_DAY
        statsBottomTabs.addTab("시간대별 매출", new JScrollPane(hourTable));      // STATS_TAB_HOUR
        statsBottomTabs.addTab("주문 목록 (취소 제외)", new JScrollPane(orderTable)); // STATS_TAB_ORDERS
        statsBottomTabs.setSelectedIndex(STATS_TAB_ORDERS);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, menuScroll, statsBottomTabs);
        split.setResizeWeight(0.4);
        split.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));
        JPanel p = new JPanel(new BorderLayout());
        p.add(north, BorderLayout.NORTH);
        p.add(split, BorderLayout.CENTER);
        return p;
    }
    /** 기간 목록을 다시 읽고(오늘이 든 기간은 주문이 없어도 포함), 고르고 있던 기간의 통계를 다시 보여 준다. */
    private void refreshStats() {
        SalesPeriod period = statsPeriod();
        LocalDate keep = (LocalDate) statsDateBox.getSelectedItem();
        if (keep != null) keep = period.start(keep);   // 일별 ↔ 주별 ↔ 월별로 바꿔도 보던 날짜가 든 기간을 고른다
        LocalDate current = period.start(LocalDate.now());
        List<LocalDate> starts = period.starts(store.orderDates(), LocalDate.now());
        updatingStatsDates = true;
        statsDateBox.removeAllItems();
        for (LocalDate d : starts) statsDateBox.addItem(d);
        statsDateBox.setSelectedItem(keep != null && starts.contains(keep) ? keep : current);
        updatingStatsDates = false;
        showStats();
    }
    /** 오늘이 든 기간을 보고 있을 때만 새로고침 (새 주문·취소가 생겼을 때 호출) */
    private void refreshStatsIfToday() {
        LocalDate sel = (LocalDate) statsDateBox.getSelectedItem();
        if (sel == null || statsPeriod().contains(sel, LocalDate.now())) refreshStats();
    }
    private void showStats() {
        LocalDate start = (LocalDate) statsDateBox.getSelectedItem();
        if (start == null) return;
        SalesPeriod period = statsPeriod();
        SalesReport r = store.salesReport(start, period.end(start));
        String text = period.describe(start) + "   총 매출 " + UiUtil.won(r.totalAmount())
                + "   ·   판매 " + r.totalQty() + "잔   ·   주문 " + r.orderCount() + "건"
                + (r.canceledCount > 0 ? "   ·   취소 " + r.canceledCount + "건" : "");
        if (period != SalesPeriod.DAY) {
            text += "   ·   하루 평균 " + UiUtil.won(r.averagePerDay()) + " (영업 " + r.salesDays() + "일)";
        }
        statsSummary.setText(text);
        statsMenuModel.setRowCount(0);
        for (SalesReport.MenuLine m : r.menuLines) {
            statsMenuModel.addRow(new Object[] { m.menuName, m.qty + "잔", UiUtil.won(m.amount) });
        }
        if (r.menuLines.isEmpty()) statsMenuModel.addRow(new Object[] { "(판매 내역 없음)", "", "" });
        statsDayModel.setRowCount(0);
        SalesReport.DayLine best = r.bestDay();
        for (SalesReport.DayLine d : r.dayLines) {
            String day = d.date.format(STATS_DAY_FMT) + (r.dayLines.size() > 1 && d == best ? "  ★ 최고" : "");
            statsDayModel.addRow(new Object[] { day, d.orderCount + "건", d.qty + "잔", UiUtil.won(d.amount) });
        }
        if (r.dayLines.isEmpty()) statsDayModel.addRow(new Object[] { "(판매 내역 없음)", "", "", "" });
        // 시간대별: 주문이 가장 많은 시간대에 ★, 비중은 막대로 표시
        statsHourModel.setRowCount(0);
        SalesReport.HourLine busiest = r.busiestHour();
        int hourTotal = r.hourOrderTotal();
        for (SalesReport.HourLine h : r.hourLines) {
            String label = h.label() + (r.hourLines.size() > 1 && h == busiest ? "  ★ 최다" : "");
            double share = hourTotal == 0 ? 0 : (double) h.orderCount / hourTotal;
            statsHourModel.addRow(new Object[] { label, h.orderCount + "건", h.qty + "잔", UiUtil.won(h.amount), share });
        }
        if (r.hourLines.isEmpty()) statsHourModel.addRow(new Object[] { "(판매 내역 없음)", "", "", "", null });
        statsOrderModel.setRowCount(0);
        for (Order o : r.orders) {
            statsOrderModel.addRow(new Object[] { o.displayNo(), statsTimeFmt.format(new Date(o.time)),
                    o.memberName + " (" + o.memberId + ")", o.summary(), UiUtil.won(o.total()), o.status.label });
        }
    }
    private void exportStatsCsv() {
        LocalDate start = (LocalDate) statsDateBox.getSelectedItem();
        if (start == null) return;
        SalesPeriod period = statsPeriod();
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("매출통계_" + period.label + "_" + period.fileTag(start) + ".csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path p = fc.getSelectedFile().toPath();
        try {
            store.exportSalesCsv(period, start, p);
            JOptionPane.showMessageDialog(this, "저장했습니다.\n" + p);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "저장 실패: " + e.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }
    // ---------------------------------------------------------------- 회원 / 로그
    private JComponent buildMemberTab() {
        JTable t = new JTable(memberModel);
        t.setRowHeight(26);
        t.setRowSorter(memberSorter);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JButton searchBtn = new JButton("검색");
        JButton resetBtn = new JButton("초기화");
        JButton withdrawBtn = new JButton("강제 탈퇴");
        withdrawBtn.addActionListener(e -> forceWithdrawMember(t));
        searchBtn.addActionListener(e -> searchMembers());
        memberSearchField.addActionListener(e -> searchMembers());
        resetBtn.addActionListener(e -> {
            memberSearchField.setText("");
            memberSorter.setRowFilter(null);
            updateMemberCount();
        });
        JPanel searchPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        searchPanel.add(new JLabel("학번 또는 이름"));
        searchPanel.add(memberSearchField);
        searchPanel.add(searchBtn);
        searchPanel.add(resetBtn);
        searchPanel.add(withdrawBtn);
        JPanel p = new JPanel(new BorderLayout());
        p.add(searchPanel, BorderLayout.NORTH);
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        p.add(memberCount, BorderLayout.SOUTH);
        return p;
    }
    private void forceWithdrawMember(JTable table) {
        int row = table.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "탈퇴시킬 회원을 먼저 선택해 주세요.");
            return;
        }
        int modelRow = table.convertRowIndexToModel(row);
        String id = String.valueOf(memberModel.getValueAt(modelRow, 0));
        String name = String.valueOf(memberModel.getValueAt(modelRow, 1));
        if (JOptionPane.showConfirmDialog(this, name + " (" + id + ") 회원을 강제 탈퇴시킬까요?",
                "회원 강제 탈퇴", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return;
        String err = server.forceWithdraw(id);
        if (err != null) {
            JOptionPane.showMessageDialog(this, err, "탈퇴 실패", JOptionPane.ERROR_MESSAGE);
            return;
        }
        refreshMembers();
        JOptionPane.showMessageDialog(this, "회원 강제 탈퇴가 완료되었습니다.");
    }
    private void searchMembers() {
        String keyword = memberSearchField.getText().trim();
        if (keyword.isEmpty()) {
            memberSorter.setRowFilter(null);
        } else {
            String pattern = "(?i)" + java.util.regex.Pattern.quote(keyword);
            memberSorter.setRowFilter(RowFilter.regexFilter(pattern, 0, 1));
        }
        updateMemberCount();
    }
    private void updateMemberCount() {
        int total = memberModel.getRowCount();
        int shown = memberSorter.getViewRowCount();
        if (memberSearchField.getText().trim().isEmpty()) {
            memberCount.setText("  가입 회원 " + total + "명");
        } else {
            memberCount.setText("  검색 결과 " + shown + "명 / 전체 " + total + "명");
        }
    }
    private void refreshMembers() {
        memberModel.setRowCount(0);
        List<Member> list = store.membersSnapshot();
        for (Member m : list) memberModel.addRow(new Object[] { m.id, m.name, m.email });
        updateMemberCount();
    }
    private JComponent buildLogTab() {
        logArea.setEditable(false);
        logArea.setLineWrap(true);
        return new JScrollPane(logArea);
    }
    private void appendLog(String msg) {
        String line = "[" + logFmt.format(new Date()) + "] " + msg + "\n";
        SwingUtilities.invokeLater(() -> {
            logArea.append(line);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }
    private void onClose() {
        if (server.isRunning()) {
            int r = JOptionPane.showConfirmDialog(this, "서버가 실행 중입니다. 종료하면 접속 중인 회원 프로그램의 연결이 끊어집니다.\n종료할까요?",
                    "종료", JOptionPane.YES_NO_OPTION);
            if (r != JOptionPane.YES_OPTION) return;
            server.stop();
        }
        dispose();
        System.exit(0);
    }
    private static DefaultTableModel readOnlyModel(String... cols) {
        return new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
    }
    /** 시간대별 주문 비중을 가로 막대 + 퍼센트로 그리는 표 칸 (가장 많은 시간대 = 칸 너비 가득) */
    private static class ShareBarRenderer extends DefaultTableCellRenderer {
        private double share;     // 0 ~ 1
        private double max = 1;   // 표에서 가장 큰 비중 (막대 길이 기준)
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
            super.getTableCellRendererComponent(t, "", sel, foc, r, c);
            share = v instanceof Double ? (Double) v : -1;
            max = 0;
            for (int i = 0; i < t.getRowCount(); i++) {
                Object o = t.getValueAt(i, c);
                if (o instanceof Double) max = Math.max(max, (Double) o);
            }
            if (max <= 0) max = 1;
            return this;
        }
        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (share < 0) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int textW = 56, pad = 4;
            int barMax = Math.max(0, getWidth() - textW - pad * 3);
            int w = (int) Math.round(barMax * (share / max));
            g2.setColor(new Color(82, 130, 196));
            g2.fillRoundRect(pad, pad + 2, w, getHeight() - pad * 2 - 4, 4, 4);
            g2.setColor(getForeground());
            String txt = String.format("%.1f%%", share * 100);
            g2.drawString(txt, pad * 2 + w, (getHeight() + g2.getFontMetrics().getAscent()) / 2 - 2);
            g2.dispose();
        }
    }
}