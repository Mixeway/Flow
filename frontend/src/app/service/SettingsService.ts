import {Injectable} from '@angular/core';
import {HttpClient} from '@angular/common/http';
import {Observable} from 'rxjs';
import {environment} from "../../environments/environment";
import {map} from "rxjs/operators";
import {LlmSourceConfigRequest, OtherConfigRequestDTO} from "../model/settings/other-config-request-dto";

@Injectable({
    providedIn: 'root'
})
export class SettingsService {
    private loginUrl = environment.backendUrl;

    constructor(private http: HttpClient) {}

    changeSca(scaConfig: any): Observable<any> {
        return this.http.post<any>(this.loginUrl + '/api/v1/admin/settings/scaconfig', scaConfig, { withCredentials: true });
    }
    changeSmtp(smtpConfig: any): Observable<any> {
        return this.http.post<any>(this.loginUrl + '/api/v1/admin/settings/smtpconfig', smtpConfig, { withCredentials: true });
    }
    get(): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/admin/settings', {withCredentials: true});
    }
    changeWiz(wizConfig: any): Observable<any> {
        return this.http.post<any>(`${this.loginUrl}/api/v1/admin/settings/wizconfig`, wizConfig, { withCredentials: true });
    }
    changeGithubAdvancedSecurity(config: { enabled: boolean }): Observable<any> {
        return this.http.post<any>(`${this.loginUrl}/api/v1/admin/settings/githubadvancedsecurityconfig`, config, { withCredentials: true });
    }
    changeOtherConfig(changeOtherConfigRequest: OtherConfigRequestDTO): Observable<any> {
        return this.http.post<any>(`${this.loginUrl}/api/v1/admin/settings/other`, changeOtherConfigRequest, { withCredentials: true });
    }

    changeLlmConfig(llmSources: LlmSourceConfigRequest[]): Observable<any> {
        return this.http.post<any>(`${this.loginUrl}/api/v1/admin/settings/llmconfig`, llmSources, { withCredentials: true });
    }

    testLlmConnectivity(llmSource: LlmSourceConfigRequest): Observable<LlmConnectivityResult> {
        return this.http.post<LlmConnectivityResult>(
            `${this.loginUrl}/api/v1/admin/settings/llmconfig/test`,
            llmSource,
            { withCredentials: true }
        );
    }

    isWizEnabled(): Observable<boolean> {
        return this.http.get<any>(`${this.loginUrl}/api/v1/admin/settings`, { withCredentials: true }).pipe(
            map(settings => settings.wizConfig?.enabled ?? false)
        );
    }

    getAdditionalScannerConfig(): Observable<any> {
        return this.http.get<any>(`${this.loginUrl}/api/v1/admin/settings/additionalscannerconfig`, { withCredentials: true });
    }

    /** Readable by any authenticated user - finding lists render SLA status per row. */
    getSlaConfig(): Observable<SlaConfig> {
        return this.http.get<SlaConfig>(`${this.loginUrl}/api/v1/settings/sla`, { withCredentials: true });
    }

    changeSlaConfig(slaConfig: SlaConfig): Observable<any> {
        return this.http.post<any>(`${this.loginUrl}/api/v1/admin/settings/slaconfig`, slaConfig, { withCredentials: true });
    }
}

/** Remediation SLA in days per severity. A null value means no SLA is tracked. */
export interface SlaConfig {
    criticalDays: number | null;
    highDays: number | null;
    mediumDays: number | null;
    lowDays: number | null;
}

export interface LlmConnectivityResult {
    ok: boolean;
    message: string;
    httpStatus?: number | null;
    elapsedMs?: number | null;
}
