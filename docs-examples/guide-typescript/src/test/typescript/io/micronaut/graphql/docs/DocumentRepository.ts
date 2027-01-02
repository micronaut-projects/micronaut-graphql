export interface DocumentRepository {

    findBody(id: string): Promise<string | null>;
}
