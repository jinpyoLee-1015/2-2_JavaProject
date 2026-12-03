package cafe.member;

import cafe.common.*;
import cafe.common.MenuItem;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.HashSet;

/** 회원 주문 화면: 메뉴 조회 · 옵션 선택 · 장바구니 · 주문 · 대기번호/진행 상태 확인 */
public class MainFrame extends JFrame implements ServerConnection.PushListener {
    private final ServerConnection conn;
    private final String myId;
    private String myName;   // 내 정보 수정으로 바뀔 수 있다
    private final String host;
    private final JLabel helloLabel = new JLabel();

    private final List<MenuItem> menu = new ArrayList<>();
    private final List<OrderItem> cart = new ArrayList<>();
    private final List<Order> myOrders = new ArrayList<>();
    private boolean leaving;

    private final JLabel queueLabel = new JLabel("현재 대기 - ");
    // 오늘 날짜와 현재 시각 (1초마다 갱신, 분 단위까지 표시)
    private final JLabel clockLabel = new JLabel(" ");
    private final SimpleDateFormat clockFmt = new SimpleDateFormat("yyyy년 MM월 dd일 (E)  HH:mm", java.util.Locale.KOREAN);
    private final Timer clockTimer = new Timer(1000, e -> updateClock());
    private final JTabbedPane tabs = new JTabbedPane();

    // 메뉴 탭
    private final DefaultTableModel menuModel = readOnly("카테고리", "메뉴", "가격", "상태");
    private final JTable menuTable = new JTable(menuModel);
    // 메뉴 검색: 카테고리 또는 메뉴 이름에 입력한 글자가 들어 있는 행만 보여 준다
    private final JTextField searchField = new JTextField(14);
    private final TableRowSorter<DefaultTableModel> menuSorter = new TableRowSorter<>(menuModel);
    private final JComboBox<String> sizeBox = new JComboBox<>(new String[] { Protocol.SIZE_BASIC, Protocol.SIZE_LARGE + " (+" + Protocol.SIZE_UP_PRICE + "원)" });
    private final JSpinner shotSpin = new JSpinner(new SpinnerNumberModel(0, 0, Protocol.MAX_SHOTS, 1));
    private final JSpinner qtySpin = new JSpinner(new SpinnerNumberModel(1, 1, Protocol.MAX_QTY, 1));
    private final JLabel priceLabel = new JLabel(" ");
    private final JButton addBtn = new JButton("장바구니 담기");
    private final JLabel stockLabel = new JLabel(" ");                // 남은 수량 (담기 영역, 폭 고정)
    private final JTextField requestField = new JTextField(20);       // 요청사항 (예: 연하게, 시럽 추가)
    private boolean updatingControls;                                  // 수량 상한을 바꾸는 동안 이벤트 무시
    // 내가 직접 취소 요청한 주문 (서버 알림이 와도 '매장에서 취소' 안내 창을 띄우지 않는다)
    private final Set<Integer> selfCanceled = new HashSet<>();
    // 공지칸 (메뉴 주문 탭 오른쪽 아래): 최근 공지를 최신 순으로 보여 준다
    private final JTextArea noticeArea = new JTextArea(4, 26);
    private final javax.swing.border.TitledBorder noticeBorder = BorderFactory.createTitledBorder("카페 공지");
    private final Timer noticeHighlight = new Timer(5000, e -> setNoticeHighlight(false));
    private final JPanel noticeBox = new JPanel(new BorderLayout());

    // 장바구니 탭
    private final DefaultTableModel cartModel = readOnly("메뉴", "옵션", "수량", "단가", "소계");
    private final JTable cartTable = new JTable(cartModel);
    private final JLabel totalLabel = new JLabel("합계 0원");

    // 내 주문 탭
    private final DefaultTableModel orderModel = readOnly("대기번호", "주문 내용", "금액", "상태", "내 앞 대기", "주문 시각", "예상 수령");
    private final JTable orderTable = new JTable(orderModel);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("MM-dd HH:mm");

    public MainFrame(ServerConnection conn, String myId, String myName, String host) {
        super("교내 카페 사전 주문 - " + myName + "님");
        this.conn = conn;
        this.myId = myId;
        this.myName = myName;
        this.host = host;

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { leave(false); }
        });

        add(buildHeader(), BorderLayout.NORTH);
        tabs.addTab("메뉴 주문", buildMenuTab());
        tabs.addTab("장바구니", buildCartTab());
        tabs.addTab("내 주문 / 대기 현황", buildOrdersTab());
        add(tabs, BorderLayout.CENTER);

        conn.setListener(this);
        refreshAll();

        setSize(1000, 640);
        setMinimumSize(new Dimension(900, 600));   // 이보다 작게 줄이면 옵션·담기 영역이 잘릴 수 있어 막는다
        setLocationRelativeTo(null);
    }

    // ---------------------------------------------------------------- 화면 구성

    private JComponent buildHeader() {
        JPanel h = new JPanel(new BorderLayout());
        h.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        updateHello();
        queueLabel.setFont(queueLabel.getFont().deriveFont(Font.BOLD));
        queueLabel.setForeground(new Color(180, 70, 0));
        JButton profile = new JButton("내 정보");
        JButton changePw = new JButton("비밀번호 변경");
        JButton logout = new JButton("로그아웃");
        JButton withdraw = new JButton("회원탈퇴");
        profile.addActionListener(e -> doEditProfile());
        changePw.addActionListener(e -> doChangePassword());
        logout.addActionListener(e -> leave(false));
        withdraw.addActionListener(e -> doWithdraw());
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        clockLabel.setFont(clockLabel.getFont().deriveFont(Font.BOLD));
        clockLabel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 10));
        updateClock();
        clockTimer.start();
        right.add(clockLabel);
        right.add(profile);
        right.add(changePw);
        right.add(logout);
        right.add(withdraw);
        h.add(helloLabel, BorderLayout.WEST);
        h.add(queueLabel, BorderLayout.CENTER);
        queueLabel.setHorizontalAlignment(SwingConstants.CENTER);
        h.add(right, BorderLayout.EAST);
        h.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY), h.getBorder()));
        return h;
    }

    private void updateClock() { clockLabel.setText(clockFmt.format(new Date())); }

    @Override public void dispose() {
        clockTimer.stop();
        noticeHighlight.stop();
        super.dispose();
    }

    private JComponent buildMenuTab() {
        menuTable.setRowHeight(28);
        menuTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        menuTable.getTableHeader().setReorderingAllowed(false);
        menuTable.setRowSorter(menuSorter);
        for (int i = 0; i < menuModel.getColumnCount(); i++) menuSorter.setSortable(i, false); // 검색만 쓰고 정렬은 막는다
        menuTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
                Component comp = super.getTableCellRendererComponent(t, v, sel, foc, r, c);
                int idx = t.convertRowIndexToModel(r);
                boolean sold = idx < menu.size() && menu.get(idx).isSoldOut();
                if (!sel) comp.setForeground(sold ? Color.LIGHT_GRAY : Color.BLACK);
                if (c == 2) setHorizontalAlignment(RIGHT); else setHorizontalAlignment(LEFT);
                return comp;
            }
        });
        menuTable.getSelectionModel().addListSelectionListener(e -> updateMenuControls());
        sizeBox.addActionListener(e -> updateMenuControls());
        shotSpin.addChangeListener(e -> updateMenuControls());
        qtySpin.addChangeListener(e -> updateMenuControls());
        addBtn.addActionListener(e -> addToCart());
        // 메뉴를 더블클릭해도 장바구니에 담기 (품절이면 안내만 한다)
        menuTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() != 2 || !SwingUtilities.isLeftMouseButton(e)) return;
                MenuItem m = selectedMenu();
                if (m == null) return;
                if (m.isSoldOut()) JOptionPane.showMessageDialog(MainFrame.this, "품절된 메뉴입니다.");
                else addToCart();
            }
        });

        JComponent opt = buildOptionPanel();
        JComponent action = buildActionPanel();

        JPanel search = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        JButton clearSearch = new JButton("지우기");
        clearSearch.addActionListener(e -> searchField.setText(""));
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyMenuFilter(); }
            @Override public void removeUpdate(DocumentEvent e) { applyMenuFilter(); }
            @Override public void changedUpdate(DocumentEvent e) { applyMenuFilter(); }
        });
        search.add(new JLabel("메뉴 검색"));
        search.add(searchField);
        search.add(clearSearch);
        JLabel hint = new JLabel("  메뉴를 더블클릭하면 장바구니에 담깁니다");
        hint.setForeground(Color.GRAY);
        search.add(hint);

        // 아래쪽: [옵션 2줄] [담기 영역: 남은 수량·합계·버튼, 폭 고정] [공지칸: 남는 폭 사용]
        // 창이 좁아지면 공지칸만 줄어들고, 옵션과 담기 영역은 항상 그대로 보인다
        JPanel south = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridy = 0;
        gc.fill = GridBagConstraints.VERTICAL;
        gc.anchor = GridBagConstraints.WEST;
        gc.gridx = 0; gc.weightx = 0;
        south.add(opt, gc);
        gc.gridx = 1;
        south.add(action, gc);
        gc.gridx = 2; gc.weightx = 1; gc.fill = GridBagConstraints.BOTH;
        south.add(buildNoticeBox(), gc);

        JPanel p = new JPanel(new BorderLayout());
        p.add(search, BorderLayout.NORTH);
        p.add(new JScrollPane(menuTable), BorderLayout.CENTER);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    /** 옵션 2줄: 1줄 = 사이즈·샷·수량, 2줄 = 요청사항 (자유 입력, 가격 변동 없음) */
    private JComponent buildOptionPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 4));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(3, 4, 3, 4);
        g.anchor = GridBagConstraints.WEST;
        g.gridy = 0;
        Component[] row = { new JLabel("사이즈"), sizeBox, new JLabel("샷 추가 (+" + Protocol.SHOT_PRICE + "원)"), shotSpin,
                new JLabel("수량"), qtySpin };
        for (int i = 0; i < row.length; i++) { g.gridx = i; p.add(row[i], g); }
        // 요청사항
        requestField.setToolTipText("예: 연하게, 진하게, 얼음 적게, 시럽 추가 (최대 " + Protocol.MAX_REQUEST + "자)");
        requestField.setMinimumSize(requestField.getPreferredSize());   // 창이 좁아도 입력칸이 찌그러지지 않게
        ((javax.swing.text.AbstractDocument) requestField.getDocument()).setDocumentFilter(new javax.swing.text.DocumentFilter() {
            @Override public void insertString(FilterBypass fb, int off, String s, javax.swing.text.AttributeSet a)
                    throws javax.swing.text.BadLocationException { replace(fb, off, 0, s, a); }
            @Override public void replace(FilterBypass fb, int off, int len, String s, javax.swing.text.AttributeSet a)
                    throws javax.swing.text.BadLocationException {
                String add = s == null ? "" : s.replace('|', '/');
                int room = Protocol.MAX_REQUEST - (fb.getDocument().getLength() - len);
                if (room <= 0) return;
                super.replace(fb, off, len, add.length() > room ? add.substring(0, room) : add, a);
            }
        });
        g.gridy = 1; g.gridx = 0;
        p.add(new JLabel("요청사항"), g);
        g.gridx = 1; g.gridwidth = 5; g.fill = GridBagConstraints.HORIZONTAL;
        p.add(requestField, g);
        JLabel hint = new JLabel("예) 연하게 · 진하게 · 얼음 적게 · 시럽 추가 (가격 변동 없음)");
        hint.setForeground(Color.GRAY);
        hint.setFont(hint.getFont().deriveFont(hint.getFont().getSize2D() - 1f));
        g.gridy = 2; g.gridx = 1; g.fill = GridBagConstraints.NONE;
        p.add(hint, g);
        return p;
    }

    /** 담기 영역 (폭 고정): 남은 수량 / 합계 / 장바구니 담기. 창 크기와 상관없이 항상 보인다 */
    private JComponent buildActionPanel() {
        JPanel p = new JPanel(new GridLayout(3, 1, 0, 4));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 1, 0, 1, new Color(225, 225, 225)),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)));
        stockLabel.setFont(stockLabel.getFont().deriveFont(Font.BOLD));
        priceLabel.setFont(priceLabel.getFont().deriveFont(Font.BOLD));
        addBtn.setFont(addBtn.getFont().deriveFont(Font.BOLD));
        p.add(stockLabel);
        p.add(priceLabel);
        p.add(addBtn);
        Dimension d = new Dimension(230, 104);
        p.setPreferredSize(d);
        p.setMinimumSize(d);
        return p;
    }

    /** 공지칸: 읽기 전용, 긴 공지는 줄바꿈, 넘치면 스크롤 */
    private JComponent buildNoticeBox() {
        noticeArea.setEditable(false);
        noticeArea.setLineWrap(true);
        noticeArea.setWrapStyleWord(true);
        noticeArea.setFont(menuTable.getFont());
        noticeArea.setBackground(new Color(250, 250, 250));
        noticeArea.setText("공지를 불러오는 중...");
        noticeHighlight.setRepeats(false);
        JScrollPane sp = new JScrollPane(noticeArea);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setPreferredSize(new Dimension(320, 92));
        sp.setMinimumSize(new Dimension(160, 60));   // 창이 좁으면 공지칸이 먼저 줄어든다
        noticeBox.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(2, 4, 6, 8), noticeBorder));
        noticeBox.add(sp, BorderLayout.CENTER);
        return noticeBox;
    }

    /** 새 공지가 오면 공지칸을 5초 동안 노란색으로 표시 (새 창은 띄우지 않는다) */
    private void setNoticeHighlight(boolean on) {
        noticeArea.setBackground(on ? new Color(255, 246, 200) : new Color(250, 250, 250));
        noticeBorder.setTitle(on ? "카페 공지 - 새 공지가 도착했습니다" : "카페 공지");
        noticeBox.repaint();
        if (on) noticeHighlight.restart();
    }

    private JComponent buildCartTab() {
        cartTable.setRowHeight(28);
        cartTable.getTableHeader().setReorderingAllowed(false);
        JButton remove = new JButton("선택 삭제");
        JButton clear = new JButton("비우기");
        JButton order = new JButton("주문하기");
        order.setFont(order.getFont().deriveFont(Font.BOLD));
        remove.addActionListener(e -> {
            int r = cartTable.getSelectedRow();
            if (r >= 0) { cart.remove(r); refreshCart(); }
        });
        clear.addActionListener(e -> { cart.clear(); refreshCart(); });
        order.addActionListener(e -> placeOrder());

        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 8));
        totalLabel.setFont(totalLabel.getFont().deriveFont(Font.BOLD, 15f));
        south.add(totalLabel);
        south.add(remove);
        south.add(clear);
        south.add(order);

        JPanel p = new JPanel(new BorderLayout());
        p.add(new JScrollPane(cartTable), BorderLayout.CENTER);
        p.add(south, BorderLayout.SOUTH);
        JLabel note = new JLabel("  결제는 매장 수령 시 진행됩니다. (이 프로그램은 결제 기능이 없습니다)");
        note.setForeground(Color.GRAY);
        p.add(note, BorderLayout.NORTH);
        return p;
    }

    private JComponent buildOrdersTab() {
        orderTable.setRowHeight(28);
        orderTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        orderTable.getTableHeader().setReorderingAllowed(false);
        int[] w = { 70, 300, 80, 90, 80, 100, 80 };
        for (int i = 0; i < w.length; i++) orderTable.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
        orderTable.getColumnModel().getColumn(3).setCellRenderer(new DefaultTableCellRenderer() {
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
        });
        JButton refresh = new JButton("새로고침");
        JButton cancel = new JButton("선택한 주문 취소 (접수 대기만)");
        refresh.addActionListener(e -> refreshAll());
        cancel.addActionListener(e -> cancelSelected());
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        top.add(refresh);
        top.add(cancel);
        JPanel p = new JPanel(new BorderLayout());
        p.add(top, BorderLayout.NORTH);
        p.add(new JScrollPane(orderTable), BorderLayout.CENTER);
        return p;
    }

    // ---------------------------------------------------------------- 메뉴 / 장바구니 동작

    /** 검색창 내용으로 메뉴 목록을 거른다 (카테고리/이름, 대소문자 구분 없음) */
    private void applyMenuFilter() {
        String q = searchField.getText().trim();
        if (q.isEmpty()) menuSorter.setRowFilter(null);
        else menuSorter.setRowFilter(RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(q), 0, 1));
        updateMenuControls();
    }

    private MenuItem selectedMenu() {
        int r = menuTable.getSelectedRow();
        if (r < 0) return null;
        int idx = menuTable.convertRowIndexToModel(r);
        return idx < menu.size() ? menu.get(idx) : null;
    }

    private String currentSize() {
        return sizeBox.getSelectedIndex() == 1 ? Protocol.SIZE_LARGE : Protocol.SIZE_BASIC;
    }

    /** 장바구니에 이미 담은 이 메뉴의 수량 (옵션이 달라도 같은 메뉴면 합친다) */
    private int inCartQty(int menuId) {
        int sum = 0;
        for (OrderItem it : cart) if (it.menuId == menuId) sum += it.qty;
        return sum;
    }

    /** 더 담을 수 있는 수량 = 남은 재고 - 장바구니에 담은 수량 */
    private int availableQty(MenuItem m) {
        return m.isSoldOut() ? 0 : Math.max(0, m.stock - inCartQty(m.id));
    }

    private void updateMenuControls() {
        if (updatingControls) return;
        MenuItem m = selectedMenu();
        if (m == null) {
            stockLabel.setText("메뉴를 선택하세요");
            stockLabel.setForeground(Color.DARK_GRAY);
            priceLabel.setText(" ");
            addBtn.setEnabled(false);
            return;
        }
        int inCart = inCartQty(m.id);
        int available = availableQty(m);
        // 수량은 '더 담을 수 있는 수량'까지만 올릴 수 있게 한다 (1회 최대 수량도 넘지 않게)
        int max = Math.max(1, Math.min(Protocol.MAX_QTY, available));
        updatingControls = true;
        SpinnerNumberModel qm = (SpinnerNumberModel) qtySpin.getModel();
        qm.setMaximum(max);
        if ((Integer) qm.getValue() > max) qm.setValue(max);
        updatingControls = false;

        int unit = OrderItem.calcUnitPrice(m.price, currentSize(), (Integer) shotSpin.getValue());
        int qty = (Integer) qtySpin.getValue();
        if (m.isSoldOut()) {
            stockLabel.setText("품절");
            stockLabel.setForeground(new Color(190, 30, 30));
            priceLabel.setText("품절된 메뉴입니다");
            addBtn.setEnabled(false);
        } else if (available <= 0) {
            stockLabel.setText("남은 수량 " + m.stock + "개 (모두 담음)");
            stockLabel.setForeground(new Color(190, 30, 30));
            priceLabel.setText("더 담을 수 없어요");
            addBtn.setEnabled(false);
        } else {
            stockLabel.setText("남은 수량 " + m.stock + "개" + (inCart > 0 ? " · 담음 " + inCart : ""));
            stockLabel.setForeground(m.stock <= Protocol.LOW_STOCK ? new Color(190, 30, 30) : new Color(30, 110, 50));
            priceLabel.setText("합계 " + UiUtil.won(unit * qty) + (qty >= available ? " (최대)" : ""));
            addBtn.setEnabled(true);
        }
    }

    private void addToCart() {
        MenuItem m = selectedMenu();
        if (m == null || m.isSoldOut()) return;
        String size = currentSize();
        int shots = (Integer) shotSpin.getValue();
        int qty = (Integer) qtySpin.getValue();
        int available = availableQty(m);
        if (qty > available) {   // 재고보다 많이 담지 못하게 (서버도 주문할 때 한 번 더 확인)
            JOptionPane.showMessageDialog(this, available <= 0
                    ? "'" + m.name + "'은(는) 남은 재고를 모두 장바구니에 담았습니다."
                    : "재고가 부족합니다. '" + m.name + "'은(는) " + available + "개까지 더 담을 수 있습니다.",
                    "장바구니", JOptionPane.WARNING_MESSAGE);
            updateMenuControls();
            return;
        }
        OrderItem item = new OrderItem(m.id, m.name, size, shots, qty, OrderItem.calcUnitPrice(m.price, size, shots),
                requestField.getText());

        for (int i = 0; i < cart.size(); i++) {
            OrderItem o = cart.get(i);
            if (o.sameAs(item)) {   // 메뉴·옵션·요청사항이 모두 같으면 수량만 합친다
                cart.set(i, o.withQty(Math.min(Protocol.MAX_QTY, o.qty + qty)));
                refreshCart();
                requestField.setText("");
                tabs.setSelectedIndex(1);
                return;
            }
        }
        cart.add(item);
        refreshCart();
        qtySpin.setValue(1);
        shotSpin.setValue(0);
        requestField.setText("");
        JOptionPane.showMessageDialog(this, "'" + m.name + "'을(를) 장바구니에 담았습니다.", "장바구니", JOptionPane.INFORMATION_MESSAGE);
    }

    private void refreshCart() {
        cartModel.setRowCount(0);
        int total = 0;
        for (OrderItem it : cart) {
            cartModel.addRow(new Object[] { it.name, it.optionText(), it.qty, UiUtil.won(it.unitPrice), UiUtil.won(it.lineTotal()) });
            total += it.lineTotal();
        }
        totalLabel.setText("합계 " + UiUtil.won(total));
        tabs.setTitleAt(1, cart.isEmpty() ? "장바구니" : "장바구니 (" + cart.size() + ")");
        updateMenuControls();   // 장바구니가 바뀌면 '더 담을 수 있는 수량'도 바뀐다
    }

    private void placeOrder() {
        if (cart.isEmpty()) {
            JOptionPane.showMessageDialog(this, "장바구니가 비어 있습니다.");
            return;
        }
        int total = 0;
        for (OrderItem it : cart) total += it.lineTotal();
        if (JOptionPane.showConfirmDialog(this, "총 " + UiUtil.won(total) + " 주문할까요?", "주문 확인",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        String packed = OrderItem.packList(new ArrayList<>(cart));
        UiUtil.async(() -> conn.request("ORDER", packed), r -> {
            if (r[0].equals("OK")) {
                cart.clear();
                refreshCart();
                JOptionPane.showMessageDialog(this,
                        "주문이 접수되었습니다!\n\n대기번호: " + (r.length > 4 ? r[4] : r[1]) + "번\n내 앞 대기: " + r[2] + "팀\n예상 소요 시간: 약 " + r[3] + "분",
                        "주문 완료", JOptionPane.INFORMATION_MESSAGE);
                tabs.setSelectedIndex(2);
            } else {
                JOptionPane.showMessageDialog(this, r[1], "주문 실패", JOptionPane.WARNING_MESSAGE);
            }
            refreshAll();
        }, this::onError);
    }

    // ---------------------------------------------------------------- 서버에서 데이터 가져오기

    private void refreshAll() {
        refreshMenu();
        refreshOrders();
        refreshQueue();
        refreshNotices();
    }

    /** 서버에서 최근 공지를 받아 공지칸에 표시 (최신 공지가 맨 위) */
    private void refreshNotices() {
        UiUtil.async(() -> conn.request("NOTICES"), r -> {
            if (!r[0].equals("OK")) return;
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < r.length; i++) {
                Notice n = Notice.fromFields(Protocol.unpack(r[i]));
                if (sb.length() > 0) sb.append("\n");
                sb.append("[").append(n.timeText()).append("] ").append(n.content);
            }
            noticeArea.setText(sb.length() == 0 ? "등록된 공지가 없습니다." : sb.toString());
            noticeArea.setCaretPosition(0);   // 최신 공지가 보이도록 맨 위로
        }, this::onError);
    }

    private void refreshMenu() {
        UiUtil.async(() -> conn.request("MENU"), r -> {
            if (!r[0].equals("OK")) return;
            int keepId = -1;
            MenuItem sel = selectedMenu();
            if (sel != null) keepId = sel.id;
            menu.clear();
            menuModel.setRowCount(0);
            for (int i = 1; i < r.length; i++) {
                MenuItem m = MenuItem.fromFields(Protocol.unpack(r[i]));
                menu.add(m);
                menuModel.addRow(new Object[] { m.category, m.name, UiUtil.won(m.price), m.isSoldOut() ? "품절" : "주문 가능" });
            }
            for (int i = 0; i < menu.size(); i++) {
                if (menu.get(i).id == keepId) {
                    int v = menuTable.convertRowIndexToView(i);
                    if (v >= 0) menuTable.setRowSelectionInterval(v, v);
                    break;
                }
            }
            updateMenuControls();
        }, this::onError);
    }

    private void refreshOrders() {
        UiUtil.async(() -> conn.request("MYORDERS"), r -> {
            if (!r[0].equals("OK")) return;
            myOrders.clear();
            orderModel.setRowCount(0);
            List<Object[]> rows = new ArrayList<>();
            for (int i = 1; i < r.length; i++) {
                String[] f = Protocol.unpack(r[i]);
                Order o = Order.fromFields(f);
                int ahead = Integer.parseInt(f[7]);
                int shownNo = f.length > 8 ? Integer.parseInt(f[8]) : o.no;   // 당일 대기번호 (없으면 고유번호)
                myOrders.add(o);
                rows.add(0, new Object[] { shownNo, o.summary(), UiUtil.won(o.total()), o.status.label,
                        o.status.isQueued() ? ahead + "팀" : "-", timeFmt.format(new Date(o.time)),
                        o.status.isQueued() ? expectedTime(ahead) : "-" });
            }
            // 최근 주문이 위로 오도록 표시 (myOrders 도 같은 순서로 맞춘다)
            java.util.Collections.reverse(myOrders);
            for (Object[] row : rows) orderModel.addRow(row);
        }, this::onError);
    }

    /** 예상 수령 시각: 지금 + (내 앞 대기 팀 수 + 1) x 주문 1건당 제조 시간 */
    private String expectedTime(int ahead) {
        long ms = System.currentTimeMillis() + (long) (ahead + 1) * Protocol.MINUTES_PER_ORDER * 60_000L;
        return new SimpleDateFormat("HH:mm").format(new Date(ms));
    }

    private void refreshQueue() {
        UiUtil.async(() -> conn.request("QUEUE"), r -> {
            if (r[0].equals("OK")) queueLabel.setText("현재 대기 " + r[1] + "팀 · 예상 약 " + r[2] + "분");
        }, this::onError);
    }

    private void cancelSelected() {
        int row = orderTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "취소할 주문을 선택해 주세요.");
            return;
        }
        int modelRow = orderTable.convertRowIndexToModel(row);
        int no = myOrders.get(modelRow).no;                    // 서버에 보낼 주문 고유번호
        Object shownNo = orderModel.getValueAt(modelRow, 0);   // 화면에 보이는 당일 대기번호
        if (JOptionPane.showConfirmDialog(this, "대기번호 " + shownNo + "번 주문을 취소할까요?", "주문 취소",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        selfCanceled.add(no);
        UiUtil.async(() -> conn.request("CANCEL", String.valueOf(no)), r -> {
            if (r[0].equals("OK")) {
                JOptionPane.showMessageDialog(this, "대기번호 " + shownNo + "번 주문을 취소했습니다.", "주문 취소",
                        JOptionPane.INFORMATION_MESSAGE);
            } else {
                selfCanceled.remove(no);
                JOptionPane.showMessageDialog(this, r[1], "취소 불가", JOptionPane.WARNING_MESSAGE);
            }
            refreshAll();
        }, e -> { selfCanceled.remove(no); onError(e); });
    }

    // ---------------------------------------------------------------- 서버 알림 (PUSH)

    @Override public void onPush(String[] f) {
        SwingUtilities.invokeLater(() -> {
            if (leaving) return;
            if (f.length >= 2 && f[1].equals("MENU")) refreshMenu();
            if (f.length >= 3 && f[1].equals(Protocol.PUSH_NOTICE)) {   // 새 창 대신 공지칸에 표시
                refreshNotices();
                setNoticeHighlight(true);
            }
            if (f.length >= 2 && f[1].equals(Protocol.PUSH_NOTICE_CLEAR)) {   // 관리자가 공지를 초기화함
                setNoticeHighlight(false);
                refreshNotices();
            }
            if (f.length >= 5 && f[1].equals("ORDER")) {
                refreshOrders();
                refreshQueue();
                if (f[4].equals(myId)) {
                    Status st = Status.fromName(f[3]);
                    int no = Integer.parseInt(f[2]);
                    // 내가 직접 취소한 주문이면 이미 안내했으므로 건너뛴다
                    boolean mine = st == Status.CANCELED && selfCanceled.remove(no);
                    if (!mine) notifyMyOrder(f.length >= 6 ? f[5] : f[2], st);
                }
            }
        });
    }

    private void notifyMyOrder(String no, Status st) {
        if (st == Status.READY) {
            Toolkit.getDefaultToolkit().beep();
            toFront();
            JOptionPane.showMessageDialog(this, "대기번호 " + no + "번 음료가 준비되었어요!\n수령대에서 받아가 주세요.",
                    "수령 가능", JOptionPane.INFORMATION_MESSAGE);
        } else if (st == Status.MAKING) {
            queueLabel.setToolTipText("대기번호 " + no + "번 제조 시작");
        } else if (st == Status.CANCELED) {   // 매장(관리자)이 취소한 경우
            Toolkit.getDefaultToolkit().beep();
            toFront();
            JOptionPane.showMessageDialog(this,
                    "대기번호 " + no + "번 주문이 매장에서 취소되었습니다.\n"
                            + "재료 소진 등 매장 사정으로 취소되었을 수 있습니다.\n"
                            + "자세한 내용은 매장에 문의해 주세요.",
                    "주문 취소 안내", JOptionPane.WARNING_MESSAGE);
        }
    }

    @Override public void onDisconnected() {
        SwingUtilities.invokeLater(() -> {
            if (leaving) return;
            leaving = true;
            JOptionPane.showMessageDialog(this, "서버와 연결이 끊어졌습니다.\n로그인 화면으로 돌아갑니다.", "연결 끊김", JOptionPane.WARNING_MESSAGE);
            backToLogin();
        });
    }

    private void onError(Exception e) {
        if (leaving) return;
        if (conn.isClosed()) return; // onDisconnected 가 처리
        JOptionPane.showMessageDialog(this, "서버와 통신하지 못했습니다.\n" + e.getMessage(), "통신 오류", JOptionPane.ERROR_MESSAGE);
    }

    // ---------------------------------------------------------------- 로그아웃 / 탈퇴

    private void leave(boolean ignored) {
        if (leaving) return;
        leaving = true;
        UiUtil.async(() -> { try { conn.request("LOGOUT"); } catch (Exception ignore) {} return null; },
                r -> backToLogin(), e -> backToLogin());
    }

    // ---------------------------------------------------------------- 내 정보 / 비밀번호 변경

    private void updateHello() {
        helloLabel.setText(myName + "님 (" + myId + ")  |  서버 " + host);
        setTitle("교내 카페 사전 주문 - " + myName + "님");
    }

    /** 서버에서 현재 이름·이메일을 받아 온 뒤 수정 창을 띄운다 */
    private void doEditProfile() {
        UiUtil.async(() -> conn.request("PROFILE"), r -> {
            if (r[0].equals("OK")) showProfileDialog(r[1], r[2]);
            else JOptionPane.showMessageDialog(this, r[1], "내 정보", JOptionPane.WARNING_MESSAGE);
        }, this::onError);
    }

    private void showProfileDialog(String curName, String curEmail) {
        JTextField name = new JTextField(curName, 16);
        JTextField email = new JTextField(curEmail, 16);
        JPasswordField pw = new JPasswordField(16);
        JPanel p = new JPanel(new GridLayout(0, 2, 6, 6));
        p.add(new JLabel("학번")); p.add(new JLabel(myId));
        p.add(new JLabel("이름")); p.add(name);
        p.add(new JLabel("이메일")); p.add(email);
        p.add(new JLabel("현재 비밀번호 (확인용)")); p.add(pw);
        if (JOptionPane.showConfirmDialog(this, p, "내 정보 수정", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        String n = name.getText().trim();
        String m = email.getText().trim();
        String pass = new String(pw.getPassword());
        if (pass.isEmpty()) {
            JOptionPane.showMessageDialog(this, "현재 비밀번호를 입력해 주세요.", "내 정보 수정", JOptionPane.WARNING_MESSAGE);
            return;
        }
        UiUtil.async(() -> conn.request("UPDATE_PROFILE", pass, n, m), r -> {
            if (r[0].equals("OK")) {
                myName = r[1];
                updateHello();
                JOptionPane.showMessageDialog(this, "내 정보가 수정되었습니다.");
            } else {
                JOptionPane.showMessageDialog(this, r[1], "수정 실패", JOptionPane.WARNING_MESSAGE);
            }
        }, this::onError);
    }

    private void doChangePassword() {
        JPasswordField cur = new JPasswordField(16);
        JPasswordField pw1 = new JPasswordField(16);
        JPasswordField pw2 = new JPasswordField(16);
        JPanel p = new JPanel(new GridLayout(0, 2, 6, 6));
        p.add(new JLabel("현재 비밀번호")); p.add(cur);
        p.add(new JLabel("새 비밀번호 (4자 이상)")); p.add(pw1);
        p.add(new JLabel("새 비밀번호 확인")); p.add(pw2);
        if (JOptionPane.showConfirmDialog(this, p, "비밀번호 변경", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        String c = new String(cur.getPassword());
        String n1 = new String(pw1.getPassword());
        String n2 = new String(pw2.getPassword());
        if (c.isEmpty() || n1.isEmpty()) {
            JOptionPane.showMessageDialog(this, "현재 비밀번호와 새 비밀번호를 모두 입력해 주세요.", "비밀번호 변경", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!n1.equals(n2)) {
            JOptionPane.showMessageDialog(this, "새 비밀번호와 확인이 일치하지 않습니다.", "비밀번호 변경", JOptionPane.WARNING_MESSAGE);
            return;
        }
        UiUtil.async(() -> conn.request("CHANGE_PW", c, n1), r -> {
            if (r[0].equals("OK")) {
                JOptionPane.showMessageDialog(this, "비밀번호가 변경되었습니다.\n다음 로그인부터 새 비밀번호를 사용하세요.");
            } else {
                JOptionPane.showMessageDialog(this, r[1], "변경 실패", JOptionPane.WARNING_MESSAGE);
            }
        }, this::onError);
    }

    private void doWithdraw() {
        JPasswordField pw = new JPasswordField(14);
        JPanel p = new JPanel(new GridLayout(0, 1, 4, 4));
        p.add(new JLabel("회원탈퇴를 진행합니다. 비밀번호를 입력해 주세요."));
        p.add(pw);
        if (JOptionPane.showConfirmDialog(this, p, "회원탈퇴", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        String pass = new String(pw.getPassword());
        UiUtil.async(() -> conn.request("WITHDRAW", pass), r -> {
            if (r[0].equals("OK")) {
                leaving = true;
                JOptionPane.showMessageDialog(this, "탈퇴가 완료되었습니다.");
                backToLogin();
            } else {
                JOptionPane.showMessageDialog(this, r[1], "탈퇴 불가", JOptionPane.WARNING_MESSAGE);
            }
        }, this::onError);
    }

    private void backToLogin() {
        conn.close();
        dispose();
        new LoginFrame().setVisible(true);
    }

    private static DefaultTableModel readOnly(String... cols) {
        return new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
    }
}