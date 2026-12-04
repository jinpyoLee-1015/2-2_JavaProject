-- 교내 카페 사전 주문 시스템 - MySQL 스키마
-- 실행 방법 (둘 중 하나)
--   1) MySQL Workbench에서 이 파일을 열고 번개(Execute) 버튼
--   2) 명령창:  mysql -u root -p --default-character-set=utf8mb4 < schema.sql
-- 여러 번 실행해도 기존 데이터는 지워지지 않는다. (처음부터 다시 만들려면 맨 아래 주석 참고)

CREATE DATABASE IF NOT EXISTS cafe
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

USE cafe;

-- 회원
CREATE TABLE IF NOT EXISTS members (
    id        VARCHAR(15)  NOT NULL COMMENT '학번',
    name      VARCHAR(20)  NOT NULL,
    email     VARCHAR(100) NOT NULL,
    pw_hash   VARCHAR(255) NOT NULL COMMENT '비밀번호 해시 (pbkdf2$반복$salt$해시)',
    joined_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_members_email (email)
);

-- 메뉴 / 재고
CREATE TABLE IF NOT EXISTS menu (
    id              INT         NOT NULL AUTO_INCREMENT,
    category        VARCHAR(30) NOT NULL,
    name            VARCHAR(50) NOT NULL,
    price           INT         NOT NULL,
    stock           INT         NOT NULL DEFAULT 0,
    manual_sold_out BOOLEAN     NOT NULL DEFAULT FALSE,
    is_new          BOOLEAN     NOT NULL DEFAULT FALSE COMMENT '신메뉴 표시',
    is_best         BOOLEAN     NOT NULL DEFAULT FALSE COMMENT '인기 BEST 표시',
    PRIMARY KEY (id),
    CONSTRAINT chk_menu_price CHECK (price >= 0),
    CONSTRAINT chk_menu_stock CHECK (stock >= 0)
);

-- 주문
-- order_no 는 주문 고유번호(계속 증가), daily_no 는 화면에 보여 줄 당일 대기번호(매일 1번부터).
-- member_id 에는 외래키를 걸지 않았다: 회원이 탈퇴해도 지난 주문 기록(통계)을 남기기 위해.
-- 그래서 member_name 도 주문 시점의 이름을 함께 저장한다.
CREATE TABLE IF NOT EXISTS orders (
    order_no    INT         NOT NULL AUTO_INCREMENT,
    daily_no    INT         NOT NULL COMMENT '당일 대기번호 (매일 1번부터)',
    member_id   VARCHAR(15) NOT NULL,
    member_name VARCHAR(20) NOT NULL,
    status      ENUM('WAITING','MAKING','READY','DONE','CANCELED') NOT NULL DEFAULT 'WAITING',
    order_time  DATETIME(3) NOT NULL,
    order_date  DATE AS (DATE(order_time)) STORED COMMENT '주문 날짜 (order_time 에서 자동 계산)',
    PRIMARY KEY (order_no),
    UNIQUE KEY uq_orders_daily (order_date, daily_no),
    KEY idx_orders_member (member_id),
    KEY idx_orders_status (status),
    KEY idx_orders_time (order_time),
    CONSTRAINT chk_orders_daily_no CHECK (daily_no >= 1)
);

-- 주문 상세 (주문 1건 : 메뉴 여러 줄)
-- menu_id 에도 외래키를 걸지 않았다: 메뉴를 삭제해도 지난 주문 기록은 유지. menu_name 은 주문 당시 이름.
CREATE TABLE IF NOT EXISTS order_items (
    id         INT         NOT NULL AUTO_INCREMENT,
    order_no   INT         NOT NULL,
    menu_id    INT         NOT NULL,
    menu_name  VARCHAR(50) NOT NULL,
    opt_size   VARCHAR(10) NOT NULL COMMENT '기본 / 라지',
    shots      INT         NOT NULL DEFAULT 0,
    qty        INT         NOT NULL,
    unit_price INT         NOT NULL COMMENT '주문 당시 단가(옵션 포함)',
    request    VARCHAR(100) NOT NULL DEFAULT '' COMMENT '요청사항 (예: 연하게, 시럽 추가)',
    PRIMARY KEY (id),
    KEY idx_items_menu (menu_id),
    CONSTRAINT chk_items_qty        CHECK (qty >= 1),
    CONSTRAINT chk_items_shots      CHECK (shots >= 0),
    CONSTRAINT chk_items_unit_price CHECK (unit_price >= 0),
    CONSTRAINT chk_items_size       CHECK (opt_size IN ('기본','라지')),
    CONSTRAINT fk_items_order FOREIGN KEY (order_no) REFERENCES orders (order_no) ON DELETE CASCADE
);

-- 관리자 공지 (회원 화면 오른쪽 아래 공지칸에 최근 공지를 보여 준다)
CREATE TABLE IF NOT EXISTS notices (
    notice_no  INT          NOT NULL AUTO_INCREMENT,
    content    VARCHAR(200) NOT NULL COMMENT '공지 내용',
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '올린 시각',
    PRIMARY KEY (notice_no),
    KEY idx_notices_time (created_at)
) COMMENT '관리자 공지';

-- 재고 변동 기록 (주문·취소·관리자 수정·메뉴 추가 때마다 한 줄씩 남는다)
-- 메뉴를 지워도 기록은 남도록 외래키는 걸지 않는다.
CREATE TABLE IF NOT EXISTS stock_log (
    log_no      INT         NOT NULL AUTO_INCREMENT,
    menu_id     INT         NOT NULL COMMENT '메뉴 번호',
    menu_name   VARCHAR(50) NOT NULL COMMENT '기록할 때의 메뉴 이름',
    change_qty  INT         NOT NULL COMMENT '변동 수량 (+/-)',
    stock_after INT         NOT NULL COMMENT '변동 후 재고',
    reason      ENUM('ORDER','CANCEL','ADMIN','NEW_MENU') NOT NULL COMMENT '주문/주문 취소/관리자 수정/메뉴 추가',
    order_no    INT         NULL     COMMENT '주문·취소로 바뀐 경우 주문 번호',
    created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (log_no),
    KEY idx_stock_log_menu (menu_id, created_at),
    KEY idx_stock_log_time (created_at),
    CONSTRAINT chk_stock_log_after CHECK (stock_after >= 0)
) COMMENT '재고 변동 기록';

-- 나만의 커스텀 메뉴 (회원이 자주 먹는 메뉴 + 옵션 + 요청사항을 저장. 회원 탈퇴·메뉴 삭제 시 함께 지워진다)
CREATE TABLE IF NOT EXISTS custom_menus (
    custom_no  INT          NOT NULL AUTO_INCREMENT,
    member_id  VARCHAR(15)  NOT NULL COMMENT '학번',
    title      VARCHAR(20)  NOT NULL COMMENT '나만의 메뉴 이름',
    menu_id    INT          NOT NULL COMMENT '메뉴 번호',
    opt_size   VARCHAR(10)  NOT NULL COMMENT '사이즈',
    shots      INT          NOT NULL DEFAULT 0 COMMENT '샷 추가',
    request    VARCHAR(100) NOT NULL DEFAULT '' COMMENT '요청사항 (예: 얼음 적게, 덜 달게)',
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (custom_no),
    KEY idx_custom_member (member_id),
    CONSTRAINT fk_custom_member FOREIGN KEY (member_id) REFERENCES members (id) ON DELETE CASCADE,
    CONSTRAINT fk_custom_menu FOREIGN KEY (menu_id) REFERENCES menu (id) ON DELETE CASCADE,
    CONSTRAINT chk_custom_shots CHECK (shots >= 0)
) COMMENT '나만의 커스텀 메뉴';

-- CHECK 제약은 MySQL 8.0.16 이상에서만 실제로 검사된다. (그 미만 버전은 문법만 받아들이고 무시)
-- 예전 구조로 이미 만든 DB 는 관리자 프로그램이 시작할 때 SchemaMigration 이 새 구조로 자동 변경한다.

-- 초기 메뉴 9개는 관리자 프로그램이 처음 실행될 때 menu 테이블이 비어 있으면 자동으로 넣는다.

-- [처음부터 다시 만들고 싶을 때만] 아래 줄의 주석을 풀고 실행 (모든 데이터 삭제됨!)
-- DROP DATABASE cafe;
