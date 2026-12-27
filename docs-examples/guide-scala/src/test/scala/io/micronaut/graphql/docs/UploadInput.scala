package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.multipart.CompletedFileUpload
// end::imports[]

// tag::clazz[]
@Introspected
case class UploadInput(files: java.util.List[CompletedFileUpload])
// end::clazz[]
