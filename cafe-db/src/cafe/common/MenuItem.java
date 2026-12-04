package cafe.common;

public class MenuItem {
    public int id;
    public String category;
    public String name;
    public int price;
    public int stock;
    /** 관리자가 수동으로 품절 처리했는지 */
    public boolean manualSoldOut;
    /** 신메뉴 표시 (관리자가 켜고 끈다. 새로 추가한 메뉴는 처음에 켜져 있다) */
    public boolean isNew;
    /** 인기 BEST 표시 (관리자가 켜고 끈다) */
    public boolean isBest;

    public MenuItem(int id, String category, String name, int price, int stock, boolean manualSoldOut) {
        this.id = id;
        this.category = category;
        this.name = name;
        this.price = price;
        this.stock = stock;
        this.manualSoldOut = manualSoldOut;
    }

    /** 수동 품절이거나 재고가 0 이하면 품절 */
    public boolean isSoldOut() { return manualSoldOut || stock <= 0; }

    public boolean isBest() { return isBest; }

    /** 화면에 붙일 표시 (예: "[BEST] [NEW] "). 없으면 빈 문자열 */
    public String badge() {
        StringBuilder sb = new StringBuilder();
        if (isBest) sb.append("[BEST] ");
        if (isNew) sb.append("[NEW] ");
        return sb.toString();
    }

    public String[] toFields() {
        return new String[] { String.valueOf(id), category, name, String.valueOf(price),
                String.valueOf(stock), String.valueOf(manualSoldOut), String.valueOf(isNew), String.valueOf(isBest) };
    }

    public static MenuItem fromFields(String[] f) {
        MenuItem m = new MenuItem(Integer.parseInt(f[0]), f[1], f[2], Integer.parseInt(f[3]),
                Integer.parseInt(f[4]), Boolean.parseBoolean(f[5]));
        if (f.length > 7) {   // 예전 형식(6칸)도 읽을 수 있게
            m.isNew = Boolean.parseBoolean(f[6]);
            m.isBest = Boolean.parseBoolean(f[7]);
        }
        return m;
    }

    public MenuItem copy() {
        MenuItem m = new MenuItem(id, category, name, price, stock, manualSoldOut);
        m.isNew = isNew;
        m.isBest = isBest;
        return m;
    }
}
