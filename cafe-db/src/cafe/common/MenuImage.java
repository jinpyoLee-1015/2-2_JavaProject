package cafe.common;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;

/**
 * 메뉴 이미지 불러오기.
 *  - 이미지 파일: src/cafe/images/ 폴더의 png. Eclipse 가 bin 으로 함께 복사한다.
 *  - 파일 이름은 영어로 한다 (예: americano.png). 한글 파일 이름은 운영체제·언어 설정에 따라 못 찾을 수 있다.
 *    메뉴 이름 → 파일 이름 연결은 아래 FILES 에 적는다.
 *  - 새 메뉴: images 폴더에 영어 이름 png 를 넣고 FILES 에 한 줄 추가.
 *    (FILES 에 없으면 '메뉴이름.png' 도 찾아본다. Windows 에서는 한글 이름도 대부분 동작)
 *  - 파일이 없으면 기본 컵 아이콘을 그려서 보여 준다 (오류 없이 동작).
 *  - 품절 메뉴는 흑백으로 보여 준다.
 * 한 번 만든 이미지는 기억해 두고 다시 쓴다.
 */
public final class MenuImage {

    private static final String DIR = "/cafe/images/";
    /** 메뉴 이름 → 이미지 파일 이름 (확장자 .png 제외) */
    private static final Map<String, String> FILES = new HashMap<>();
    static {
        FILES.put("아메리카노", "americano");
        FILES.put("카페라떼", "cafe_latte");
        FILES.put("바닐라라떼", "vanilla_latte");
        FILES.put("카푸치노", "cappuccino");
        FILES.put("초코라떼", "choco_latte");
        FILES.put("딸기라떼", "strawberry_latte");
        FILES.put("레몬에이드", "lemonade");
        FILES.put("아이스티", "iced_tea");
        FILES.put("크로플", "croffle");
        FILES.put("에스프레소", "espresso");
        FILES.put("콜드브루", "cold_brew");
        FILES.put("카라멜마키아토", "caramel_macchiato");
        FILES.put("돌체라떼", "dolce_latte");
        FILES.put("녹차라떼", "green_tea_latte");
        FILES.put("고구마라떼", "sweet_potato_latte");
        FILES.put("자몽에이드", "grapefruit_ade");
        FILES.put("청포도에이드", "green_grape_ade");
        FILES.put("캐모마일티", "chamomile_tea");
        FILES.put("얼그레이티", "earl_grey_tea");
        FILES.put("치즈케이크", "cheesecake");
        FILES.put("초코쿠키", "choco_cookie");
    }
    private static final Map<String, ImageIcon> CACHE = new HashMap<>();

    private MenuImage() {}

    /** 메뉴 이미지 (size x size 픽셀). gray = true 면 흑백 (품절 표시용) */
    public static synchronized ImageIcon get(String menuName, int size, boolean gray) {
        String key = menuName + "|" + size + "|" + gray;
        ImageIcon cached = CACHE.get(key);
        if (cached != null) return cached;
        BufferedImage src = load(menuName);
        BufferedImage img = src != null ? scale(src, size) : placeholder(size);
        if (gray) img = toGray(img);
        ImageIcon icon = new ImageIcon(img);
        CACHE.put(key, icon);
        return icon;
    }

    /** 이미지 파일을 다시 읽게 한다 (이미지를 바꾼 뒤) */
    public static synchronized void clearCache() {
        CACHE.clear();
    }

    private static BufferedImage load(String menuName) {
        try {
            String file = FILES.get(menuName == null ? "" : menuName.trim());
            URL url = file != null ? MenuImage.class.getResource(DIR + file + ".png") : null;
            if (url == null) url = MenuImage.class.getResource(DIR + menuName + ".png");   // 메뉴이름.png 도 찾아본다
            return url == null ? null : ImageIO.read(url);
        } catch (Exception e) {
            return null;   // 깨진 파일이면 기본 아이콘
        }
    }

    /** 부드럽게 줄이기 (큰 이미지는 여러 번 나눠 줄여서 계단 현상을 막는다) */
    private static BufferedImage scale(BufferedImage src, int size) {
        BufferedImage cur = src;
        int w = src.getWidth(), h = src.getHeight();
        while (w / 2 >= size && h / 2 >= size) {
            w /= 2;
            h /= 2;
            cur = draw(cur, w, h);
        }
        return draw(cur, size, size);
    }

    private static BufferedImage draw(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /** 이미지 파일이 없는 메뉴용 기본 아이콘: 연한 원 위의 흰 컵 */
    private static BufferedImage placeholder(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        float s = size / 100f;
        g.setColor(new Color(236, 236, 240));
        g.fillOval(Math.round(3 * s), Math.round(3 * s), Math.round(94 * s), Math.round(94 * s));
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(5 * s));
        g.drawRoundRect(Math.round(64 * s), Math.round(40 * s), Math.round(16 * s), Math.round(22 * s), Math.round(10 * s), Math.round(10 * s));
        g.fillRoundRect(Math.round(24 * s), Math.round(32 * s), Math.round(46 * s), Math.round(42 * s), Math.round(12 * s), Math.round(12 * s));
        g.fillOval(Math.round(16 * s), Math.round(70 * s), Math.round(64 * s), Math.round(10 * s));
        g.setColor(new Color(180, 180, 190));
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(9, Math.round(13 * s))));
        FontMetrics fm = g.getFontMetrics();
        String t = "?";
        g.drawString(t, Math.round(47 * s) - fm.stringWidth(t) / 2, Math.round(60 * s));
        g.dispose();
        return img;
    }

    private static BufferedImage toGray(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < src.getHeight(); y++) {
            for (int x = 0; x < src.getWidth(); x++) {
                int argb = src.getRGB(x, y);
                int a = argb >>> 24, r = (argb >> 16) & 255, gr = (argb >> 8) & 255, b = argb & 255;
                int v = (r * 30 + gr * 59 + b * 11) / 100;
                v = v + (255 - v) / 3;                       // 조금 더 밝게 (흐릿하게)
                out.setRGB(x, y, (a << 24) | (v << 16) | (v << 8) | v);
            }
        }
        return out;
    }
}
