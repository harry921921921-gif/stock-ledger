# 管理者忘記密碼的復原步驟（spec DR-030）

一般使用者忘記密碼時，由管理者到「設定 → 使用者管理」重設。**如果唯一的管理者忘了自己的密碼**，系統裡沒有人能幫他重設，只能由維護者直接改資料庫。這份文件就是在說明怎麼改。

> [!TIP]
> 最好的預防方式是**至少設兩個管理者**。其中一個忘記密碼時，另一個可以在「使用者管理」幫他重設，就不用照這份文件做。

> [!NOTE]
> 改 `.env` 的 `ADMIN_PASSWORD` **沒有用**。初始管理者只有在 `app_user` 表是空的時候才會建立（`AdminBootstrap`），之後改 `.env` 都不會生效。

## 需要的東西

- 這台電腦上的系統正在跑（`docker compose ps` 看得到 `app` 和 `db`）。
- 電腦有裝 Java 21 JDK（開發這個專案時就已經裝了；在 PowerShell 輸入 `java -version` 確認）。
- 所有指令都在專案資料夾的 PowerShell 裡執行。

## 步驟

### 1. 產生新密碼的雜湊

資料庫存的不是密碼本身，而是 BCrypt 雜湊。雜湊要用 app 裡同一套 Spring Security 的程式產生，所以要先從 app 容器把它的 jar 拿出來。

在暫存資料夾準備工具：

```powershell
$work = Join-Path $env:TEMP "stock-ledger-recovery"
New-Item -ItemType Directory -Force $work | Out-Null
docker compose cp app:/app/app.jar "$work\app.jar"
Push-Location $work
jar xf app.jar BOOT-INF/lib
```

在同一個資料夾建立 `BcryptHash.java`，內容如下（可以用記事本存，編碼選 UTF-8）：

```java
import java.io.BufferedReader;
import java.io.Console;
import java.io.InputStreamReader;
import org.springframework.security.crypto.bcrypt.BCrypt;

public class BcryptHash {
	public static void main(String[] args) throws Exception {
		Console console = System.console();
		String password;
		if (console != null) {
			password = new String(console.readPassword("新密碼（至少 8 個字元，輸入時不會顯示）："));
			String again = new String(console.readPassword("再輸入一次："));
			if (!password.equals(again)) {
				System.err.println("兩次輸入不一樣，請重來");
				System.exit(1);
			}
		} else {
			password = new BufferedReader(new InputStreamReader(System.in)).readLine();
		}
		if (password == null || password.length() < 8) {
			System.err.println("密碼至少要 8 個字元");
			System.exit(1);
		}
		String hash = "{bcrypt}" + BCrypt.hashpw(password, BCrypt.gensalt(10));
		if (!BCrypt.checkpw(password, hash.substring("{bcrypt}".length()))) {
			System.err.println("產生的雜湊驗證失敗，請重來");
			System.exit(1);
		}
		System.out.println(hash);
	}
}
```

執行它，照提示輸入新密碼兩次：

```powershell
java -cp "BOOT-INF/lib/*" BcryptHash.java
```

畫面最後會印出一行 `{bcrypt}$2a$10$...` 開頭的文字（大約 70 個字元），**整行**複製起來，下一步會用到。前面的 `{bcrypt}` 也要一起複製，app 是靠它判斷用哪種演算法。

### 2. 寫進資料庫

進入 MySQL：

```powershell
docker compose exec db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot stock_manager'
```

先找出管理者帳號。連帳號都忘了的話，也是看這裡：

```sql
SELECT id, username, role, disabled, failed_login_count, locked_until
FROM app_user WHERE role = 'ADMIN';
```

把雜湊寫進去，同時解除登入鎖定。`貼上雜湊` 換成上一步複製的整行，`管理者的 id` 換成上面查到的 id：

```sql
UPDATE app_user
SET password_hash = '貼上雜湊',
    failed_login_count = 0,
    locked_until = NULL,
    disabled = FALSE
WHERE id = 管理者的id AND role = 'ADMIN';
```

畫面要顯示 `Query OK, 1 row affected`。如果是 `0 rows affected`，表示 id 打錯了，請重新查一次。確認之後輸入 `exit` 離開。

不需要重啟 app，改完馬上生效。

### 3. 登入並清掉暫存檔

1. 用新密碼登入 `http://127.0.0.1:8080`，確認可以進去。
2. 刪掉暫存資料夾，裡面的 jar 不需要留著：

```powershell
Pop-Location
Remove-Item -Recurse -Force (Join-Path $env:TEMP "stock-ledger-recovery")
```

3. 把新密碼存進密碼管理器。順便在「設定 → 使用者管理」再建一個管理者，下次就不用再走這份流程。

## 常見問題

- **`jar` 或 `java` 找不到**：電腦沒裝 JDK，或沒加進 PATH。請裝 Temurin 21 JDK。
- **登入還是失敗**：
  - 確認貼上的雜湊有包含 `{bcrypt}`，前後也沒有多出空白。
  - 確認改的是正確的 `id`。
- **之前勾過「記住我」的瀏覽器被登出**：這是正常的。換密碼後，舊的「記住我」都會失效。

這份流程 2026-12-19 在本機預覽環境實際測過：換雜湊後用新密碼可以登入，換回原本的雜湊後也能用舊密碼登入。
