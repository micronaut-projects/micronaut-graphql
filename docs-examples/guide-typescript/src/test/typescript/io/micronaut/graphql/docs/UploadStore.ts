import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";

@Singleton
@OneObject
export class UploadStore {

    private readonly files = new Map<string, string>();

    save(name: string, file: string): void {
        this.files.set(name, file);
    }

    /**
     * @param name the name of a file
     * @returns the content type and the content of the file, if it was stored
     */
    stored(name: string): string | null {
        return this.files.get(name) ?? null;
    }
}
