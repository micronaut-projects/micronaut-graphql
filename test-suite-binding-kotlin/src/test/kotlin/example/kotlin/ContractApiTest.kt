package example.kotlin

import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
class ContractApiTest {

    @Inject
    lateinit var executor: GraphQLExecutor

    private fun run(query: String): Any? {
        val result = executor.execute(GraphQLRequest.builder(query).build()).toCompletableFuture().get()
        assertEquals(emptyList<Any>(), result.errors)
        return result.getData<Any>()
    }

    @Test
    fun aResolverContractBindsWithoutAnnotationsOnTheImplementation() {
        assertEquals(
            mapOf(
                "volumes" to listOf(mapOf("title" to "limit=3", "shout" to "limit=3:true", "batchedTitle" to "batched limit=3")),
                "volume" to mapOf("id" to "7"),
                "volumeDefault" to "default",
                "volumeSuspend" to "suspend x",
                "volumeTenant" to "tenant=null",
                "volumeCount" to 1,
                "volumeNumber" to 5,
                "volumeAge" to 1,
                "volumeNextAge" to 2,
                "volumePlace" to "shelf"
            ),
            run("""{ volumes(first: 3) { title shout(upper: true) batchedTitle } volume(id: "7") { id }
                     volumeDefault volumeSuspend(name: "x") volumeTenant volumeCount volumeNumber(number: 5)
                     volumeAge(years: 1) volumeNextAge(number: 1) volumePlace }""")
        )
        assertEquals(mapOf("addVolume" to mapOf("title" to "new")), run("""mutation { addVolume(title: "new") { title } }"""))
    }

    @Test
    fun aContractWithATypeVariableInATypeArgumentBinds() {
        assertEquals(
            mapOf(
                "volumeList" to "a, b",
                "volumeSet" to "c",
                "volumeNested" to "d, null",
                "volumeLabels" to "labels=null",
                "volumeShelves" to "shelves=null"
            ),
            run("""{ volumeList(ids: ["a", "b"]) volumeSet(ids: ["c"]) volumeNested(ids: [["d", null]])
                     volumeLabels volumeShelves }""")
        )
    }
}
