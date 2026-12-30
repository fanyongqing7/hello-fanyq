-- MySQL 8.4 手写题。先选择独立练习库，在新会话运行一次，保持该连接继续答题。
-- 所有表仅当前会话可见，断开物理连接时自动移除。遇到同名临时表错误请停止并换新连接。

-- 第 1、2 题让第一名并列，另一个部门仅有一人，用于区分名次与行号。
CREATE TEMPORARY TABLE rv_staff (
  id INT PRIMARY KEY, dept CHAR(1) NOT NULL, salary INT NOT NULL
);
INSERT INTO rv_staff (id, dept, salary) VALUES
  (1,'A',100),(2,'A',100),(3,'A',90),(4,'A',80),(5,'A',70),(6,'B',60);

-- 第 3、7 题保留同日重复访问和观察期最后一天才首次登录的用户。
CREATE TEMPORARY TABLE rv_login (uid INT NOT NULL, d DATE NOT NULL);
INSERT INTO rv_login (uid, d) VALUES
  (1,'2026-01-01'),(1,'2026-01-01'),(1,'2026-01-02'),(1,'2026-01-03'),
  (1,'2026-01-05'),(2,'2026-01-01'),(2,'2026-01-03'),(3,'2026-01-06'),
  (4,'2026-01-02'),(4,'2026-01-04');

-- 第 4、6、8、9 题用三位用户区分零订单、未支付和已支付。金额单位为分。
CREATE TEMPORARY TABLE rv_users (id INT PRIMARY KEY);
INSERT INTO rv_users (id) VALUES (1),(2),(3);
CREATE TEMPORARY TABLE rv_orders (
  id INT PRIMARY KEY, user_id INT NOT NULL, status VARCHAR(12) NOT NULL,
  amount INT NOT NULL, created_at DATETIME NOT NULL
);
-- 留出没有销售的月份、一个零元月和两笔同秒订单，验证同比、除零与排序。
INSERT INTO rv_orders (id, user_id, status, amount, created_at) VALUES
  (11,1,'PAID',100,'2025-03-01 10:00:00'),
  (12,1,'PAID',0,'2026-01-15 09:00:00'),
  (13,1,'PAID',120,'2026-02-28 11:00:00'),
  (14,1,'PAID',60,'2026-03-02 12:00:00'),
  (15,1,'PAID',90,'2026-03-02 12:00:00'),
  (16,2,'PENDING',800,'2026-03-04 08:00:00');

-- 第 5、10 题按用户和事件顺序判断连续性。再次出现的 A 事件与首段不相连。
CREATE TEMPORARY TABLE rv_events (
  id INT PRIMARY KEY, uid INT NOT NULL, action_name CHAR(1) NOT NULL
);
INSERT INTO rv_events (id, uid, action_name) VALUES
  (1,1,'A'),(3,1,'A'),(4,1,'A'),(5,1,'B'),(6,1,'A'),(7,2,'A'),(9,2,'A');
