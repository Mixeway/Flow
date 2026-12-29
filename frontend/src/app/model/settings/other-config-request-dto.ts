export interface LlmSourceConfigRequest {
    source: string;
    enabled: boolean;
    apiUrl: string;
    apiKey: string;
    model: string;
    contextWindow: number;
    scanConcurrency: number;
    batchTimeoutMinutes: number;
    severities: string[];
    reasoningEffort: string;
    disableThinking: boolean;
    sendRawValue: boolean;
}

export interface OtherConfigRequestDTO {
    geminiApiKey?: string;
}
