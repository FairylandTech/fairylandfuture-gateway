# TODO

## 缺陷

以下问题都写测试复现过,按影响排序。修复时把复现方法写成正式的测试,每项单独提交。

### 1. Kong 响应慢时,整个管理 API 不可用

- [x] 修复

**位置**:`gateway-application/src/main/java/com/fairylandfuture/gateway/application/publish/ConfigPublisher.java` 的 `change()`

**现象**:Kong 每次加载配置需要 3 秒时,同时提交 12 个修改,此时查询站点也会失败,提示取不到数据库连接。登录同样要查数据库,所以所有需要密钥的接口都受影响。网站访问不受影响。

**原因**:每个修改先取得数据库连接,再等待全局锁,并且在等待 Kong 响应期间一直占用连接。连接池只有 10 个连接,很快被排队的修改占满。

**思路**:manager 只运行一个实例,先在进程内排队,轮到自己时再取数据库连接。等待超过一定时间后返回 503。数据库锁保留,作为额外保护。

**完成标准**:Kong 变慢且有 12 个修改排队时,查询站点仍能立即返回。

### 2. Kong 没有响应时,已经签好的证书会丢失

- [x] 修复

**位置**:`gateway-application/src/main/java/com/fairylandfuture/gateway/application/service/CertificateIssuer.java` 的 `issue()`

**现象**:Kong 故障期间重试 3 次,证书机构签发了 3 张证书,数据库一张都没有保存。

**原因**:保存证书和下发配置在同一个事务里,下发失败时,证书也一起回滚。每次重试都会重新签发,消耗 Let's Encrypt 对同一域名的签发额度。

**思路**:证书签发后先单独保存,再下发配置。Kong 没有响应时不算签发失败,由每分钟一次的自动修复补发。

**注意**:如果是 Kong 明确拒绝了这张证书(返回 400),不能把它留在配置里,否则之后的所有修改都会被拒绝。

**完成标准**:Kong 故障期间只签发一次;Kong 恢复后证书自动生效。

### 3. 切换证书机构后,反复重启会连续申请证书

- [x] 修复

**位置**:`gateway-infrastructure/src/main/java/com/fairylandfuture/gateway/infrastructure/persistence/mapper/CertificateMapper.java` 的 `selectDue()`

**现象**:把 `ACME_DIRECTORY` 从测试环境改为正式环境后,如果 manager 在申请途中重启,启动后会立即再次申请,不等待 15 分钟。

**原因**:`markAttempt()` 通过推迟 `next_attempt_at` 防止连续申请,但“证书机构已更换”这个条件不检查该时间。

**思路**:证书机构已更换时,也要求距离上次申请超过 15 分钟。

**完成标准**:切换证书机构后会立即申请一次;申请途中重启,15 分钟内不再申请。

### 4. 同时创建同名用户时返回 500

- [x] 修复

**位置**:`gateway-application/src/main/java/com/fairylandfuture/gateway/application/service/UserServiceApplication.java` 的 `create()`

**现象**:同时提交 8 个同名用户,1 个成功,其余 7 个返回 500,应该返回 409。数据没有问题,数据库的唯一约束保证只创建一个。

**原因**:先查询是否重名,再插入,两步之间可能有其他请求插入了同名用户。

**思路**:插入时捕获唯一约束冲突,返回 409。

**完成标准**:同时提交 8 个同名用户,1 个返回 201,其余返回 409。
