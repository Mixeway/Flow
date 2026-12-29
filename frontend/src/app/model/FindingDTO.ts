export class FindingDTO {
    id: number = 0;
    name: string = "";
    location: string = "";
    source: string = "";
    status: string = "";
    severity: string = "";
    inserted: string = "";
    last_seen: string= "";
    ai_verification_grade: string = "";
    ai_verification_confidence: number | null = null;
    original_severity: string | null = null;
    ai_classification: string | null = null;
    ai_overridden_by_user: boolean = false;
}
interface Comment {
    inserted: string;
    message: string;
    author: string;
}

export class SingleFindingDTO {
    vulnsResponseDto: FindingDTO | undefined;
    description: string = "";
    recommendation: string = "";
    explanation: string = "";
    refs:string = "";
    comments: Comment[] = [];
    ai_verification_reasoning: string = "";
    ai_verification_recommendation: string = "";
}