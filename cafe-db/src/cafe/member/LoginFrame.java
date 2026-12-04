package cafe.member;

import cafe.common.Protocol;
import cafe.common.UiUtil;

import javax.swing.*;
import java.awt.*;
import java.util.prefs.Preferences;

/** 서버 주소 입력 + 로그인 + 회원가입 */
public class LoginFrame extends JFrame {
    private static final Preferences PREFS = Preferences.userNodeForPackage(LoginFrame.class);

    private final JTextField hostField = new JTextField(PREFS.get("host", ""), 14);
    private final JTextField portField = new JTextField(PREFS.get("port", String.valueOf(Protocol.DEFAULT_PORT)), 5);
    private final JTextField idField = new JTextField(PREFS.get("id", ""), 14);
    private final JPasswordField pwField = new JPasswordField(14);
    private final JCheckBox showPw = new JCheckBox("비밀번호 보기");
    // 체크하면 로그인 성공 시 학번을 기억해 두었다가 다음 실행 때 자동으로 채워 준다
    private final JCheckBox saveId = new JCheckBox("아이디 저장", PREFS.getBoolean("saveId", true));
    private final JButton loginBtn = new JButton("로그인");
    private final JButton signupBtn = new JButton("회원가입");
    private final JLabel status = new JLabel(" ");

    public LoginFrame() {
        super("교내 카페 사전 주문");
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        JLabel title = new JLabel("교내 카페 사전 주문", SwingConstants.CENTER);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 22f));
        title.setBorder(BorderFactory.createEmptyBorder(16, 0, 8, 0));

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(8, 24, 8, 24));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(4, 4, 4, 4);
        g.anchor = GridBagConstraints.WEST;

        JPanel server = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        server.add(hostField);
        server.add(new JLabel(":"));
        server.add(portField);
        addRow(form, g, 0, "서버 주소", server);
        addRow(form, g, 1, "학번", idField);
        addRow(form, g, 2, "비밀번호", pwField);
        JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        checks.add(saveId);
        checks.add(showPw);
        g.gridx = 1; g.gridy = 3;
        form.add(checks, g);

        JLabel hint = new JLabel("<html><font color='gray'>서버 주소는 관리자 프로그램 상단에 표시된 IP를 입력하세요.</font></html>");
        g.gridx = 0; g.gridy = 4; g.gridwidth = 2;
        form.add(hint, g);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 6));
        buttons.add(loginBtn);
        buttons.add(signupBtn);
        status.setHorizontalAlignment(SwingConstants.CENTER);
        status.setForeground(Color.GRAY);

        // 오른쪽 아래 구석: 비밀번호 분실 안내 (링크처럼 작게)
        JButton lostPw = new JButton("비밀번호를 잊으셨나요?");
        lostPw.setBorderPainted(false);
        lostPw.setContentAreaFilled(false);
        lostPw.setFocusPainted(false);
        lostPw.setMargin(new Insets(0, 0, 0, 0));
        lostPw.setForeground(new Color(40, 90, 170));
        lostPw.setFont(lostPw.getFont().deriveFont(lostPw.getFont().getSize2D() - 1f));
        lostPw.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        lostPw.addActionListener(e -> showLostPasswordGuide());
        JPanel corner = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        corner.add(lostPw);

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(status, BorderLayout.NORTH);
        bottom.add(corner, BorderLayout.SOUTH);

        JPanel south = new JPanel(new BorderLayout());
        south.add(buttons, BorderLayout.CENTER);
        south.add(bottom, BorderLayout.SOUTH);
        south.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));

        add(title, BorderLayout.NORTH);
        add(form, BorderLayout.CENTER);
        add(south, BorderLayout.SOUTH);

        loginBtn.addActionListener(e -> doLogin());
        pwField.addActionListener(e -> doLogin());
        signupBtn.addActionListener(e -> doSignup());
        char echo = pwField.getEchoChar();      // 원래 가림 문자 (●, * 등)
        showPw.addActionListener(e -> pwField.setEchoChar(showPw.isSelected() ? (char) 0 : echo));
        getRootPane().setDefaultButton(loginBtn);

        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(null);
    }

    /** 비밀번호 분실 안내: 매장에서 학생증으로 본인 확인 → 관리자가 탈퇴 처리 → 같은 학번으로 재가입 */
    private void showLostPasswordGuide() {
        JOptionPane.showMessageDialog(this,
                "학생증을 지참하고 매장에 방문해 주세요.\n"
                        + "관리자가 본인 확인 후 계정을 탈퇴 처리해 드리면,\n"
                        + "같은 학번으로 다시 가입하실 수 있습니다.\n\n"
                        + "※ 다시 가입해도 이전 주문 내역은 그대로 유지됩니다.",
                "비밀번호 분실 안내", JOptionPane.INFORMATION_MESSAGE);
    }

    private void addRow(JPanel p, GridBagConstraints g, int row, String label, JComponent c) {
        g.gridwidth = 1;
        g.gridy = row;
        g.gridx = 0;
        p.add(new JLabel(label), g);
        g.gridx = 1;
        p.add(c, g);
    }

    private ServerConnection connect() throws Exception {
        String host = hostField.getText().trim();
        if (host.isEmpty()) throw new IllegalArgumentException("서버 주소를 입력해 주세요.");
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("포트는 숫자로 입력해 주세요.");
        }
        return new ServerConnection(host, port);
    }

    private void busy(boolean b, String msg) {
        loginBtn.setEnabled(!b);
        signupBtn.setEnabled(!b);
        status.setText(msg);
    }

    private static String friendly(Exception e) {
        if (e instanceof IllegalArgumentException) return e.getMessage();
        return "서버에 연결할 수 없습니다. 주소·포트, 같은 와이파이인지, 관리자 서버가 켜져 있는지 확인해 주세요.\n(" + e.getMessage() + ")";
    }

    private void doLogin() {
        String id = idField.getText().trim();
        String pw = new String(pwField.getPassword());
        if (id.isEmpty() || pw.isEmpty()) {
            JOptionPane.showMessageDialog(this, "학번과 비밀번호를 입력해 주세요.");
            return;
        }
        busy(true, "서버에 연결하는 중...");
        UiUtil.async(() -> {
            ServerConnection conn = connect();
            try {
                String[] r = conn.request("LOGIN", id, pw);
                if (!r[0].equals("OK")) {
                    conn.close();
                    return new Object[] { null, r[1] };
                }
                return new Object[] { conn, r[1] };
            } catch (Exception e) {
                conn.close();
                throw e;
            }
        }, res -> {
            busy(false, " ");
            if (res[0] == null) {
                JOptionPane.showMessageDialog(this, res[1], "로그인 실패", JOptionPane.WARNING_MESSAGE);
                return;
            }
            PREFS.put("host", hostField.getText().trim());
            PREFS.put("port", portField.getText().trim());
            PREFS.putBoolean("saveId", saveId.isSelected());
            if (saveId.isSelected()) PREFS.put("id", id);
            else PREFS.remove("id");
            pwField.setText("");
            MainFrame main = new MainFrame((ServerConnection) res[0], id, (String) res[1], hostField.getText().trim());
            main.setVisible(true);
            dispose();
        }, e -> {
            busy(false, " ");
            JOptionPane.showMessageDialog(this, friendly(e), "연결 실패", JOptionPane.ERROR_MESSAGE);
        });
    }

    private void doSignup() {
        JTextField id = new JTextField(14);
        JTextField name = new JTextField(14);
        // 이메일: 아이디 입력 + @ + 도메인 선택 (마지막 항목 "직접 입력"을 고르면 도메인을 직접 쓴다)
        final String CUSTOM = "직접 입력";
        JTextField emailId = new JTextField(8);
        JComboBox<String> domainBox = new JComboBox<>(new String[] { "gmail.com", "naver.com", "sunmoon.ac.kr", CUSTOM });
        JTextField domainField = new JTextField(14);
        domainField.setEnabled(false);
        domainBox.addActionListener(e -> {
            boolean custom = CUSTOM.equals(domainBox.getSelectedItem());
            domainField.setEnabled(custom);
            if (custom) domainField.requestFocusInWindow();
            else domainField.setText("");
        });
        JPanel emailRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        emailRow.add(emailId);
        emailRow.add(new JLabel("@"));
        emailRow.add(domainBox);
        JPasswordField pw = new JPasswordField(14);
        JPasswordField pw2 = new JPasswordField(14);
        JPanel p = new JPanel(new GridLayout(0, 2, 6, 6));
        p.add(new JLabel("학번 (숫자 " + Protocol.STUDENT_ID_LENGTH + "자리)")); p.add(id);
        p.add(new JLabel("이름")); p.add(name);
        p.add(new JLabel("이메일")); p.add(emailRow);
        p.add(new JLabel("도메인 직접 입력")); p.add(domainField);
        p.add(new JLabel("비밀번호 (4자 이상)")); p.add(pw);
        p.add(new JLabel("비밀번호 확인")); p.add(pw2);
        JCheckBox show = new JCheckBox("비밀번호 표시");
        char echo = pw.getEchoChar();
        show.addActionListener(e -> {
            char c = show.isSelected() ? (char) 0 : echo;
            pw.setEchoChar(c);
            pw2.setEchoChar(c);
        });
        p.add(new JLabel("")); p.add(show);

        if (JOptionPane.showConfirmDialog(this, p, "회원가입", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        if (!Protocol.isValidStudentId(id.getText().trim())) {   // 서버에 보내기 전에 바로 알려 준다 (서버도 한 번 더 확인)
            JOptionPane.showMessageDialog(this, Protocol.STUDENT_ID_ERROR, "가입 실패", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String local = emailId.getText().trim();
        String domain = CUSTOM.equals(domainBox.getSelectedItem())
                ? domainField.getText().trim().replaceFirst("^@+", "")
                : (String) domainBox.getSelectedItem();
        if (local.isEmpty() || local.contains("@") || domain.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "이메일을 정확히 입력해 주세요.\n(@ 앞에는 아이디만 쓰고, 도메인은 목록에서 고르거나 직접 입력해 주세요.)",
                    "가입 실패", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String emailText = local + "@" + domain;
        String a = new String(pw.getPassword());
        if (!a.equals(new String(pw2.getPassword()))) {
            JOptionPane.showMessageDialog(this, "비밀번호 확인이 일치하지 않습니다.");
            return;
        }
        busy(true, "가입 처리 중...");
        UiUtil.async(() -> {
            try (ServerConnection conn = connect()) {
                return conn.request("SIGNUP", id.getText(), name.getText(), emailText, a);
            }
        }, r -> {
            busy(false, " ");
            if (r[0].equals("OK")) {
                idField.setText(id.getText().trim());
                JOptionPane.showMessageDialog(this, "가입이 완료되었습니다. 로그인해 주세요.");
                pwField.requestFocus();
            } else {
                JOptionPane.showMessageDialog(this, r[1], "가입 실패", JOptionPane.WARNING_MESSAGE);
            }
        }, e -> {
            busy(false, " ");
            JOptionPane.showMessageDialog(this, friendly(e), "연결 실패", JOptionPane.ERROR_MESSAGE);
        });
    }
}