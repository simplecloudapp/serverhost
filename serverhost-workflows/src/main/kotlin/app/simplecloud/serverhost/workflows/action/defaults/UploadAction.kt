package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.shared.http.GuardedHttpClient
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import app.simplecloud.serverhost.workflows.util.StepParameters
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Uploads a file to a URL.
 *
 * Parameters:
 * - from: String - Path to the file to upload.
 * - to: String - Target URL.
 * - method: String = PUT - HTTP method.
 * - authorization-bearer: String (optional) - Bearer token for authorization.
 *
 * After the response, the variables `upload.response.code` and `upload.response.body` (the first 64 KiB) hold its
 * status code and body, read as `{{ vars.upload.response.code }}`.
 *
 * The target URL may contain placeholders, so it is sent through a [GuardedHttpClient] like any other URL that can
 * come from outside the serverhost: HTTPS and public addresses only, unless the host is trusted. Redirects are not
 * followed.
 */
class UploadAction(
    private val httpClient: GuardedHttpClient,
) : WorkflowAction {
    private val logger = LogManager.getLogger(UploadAction::class.java)

    override fun getIdentifier(): String = "simplecloud/upload"

    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        val contextNode = context.getContextNode()
        val stepParameters = StepParameters(parameters, contextNode)
        val from = stepParameters.string("from")
            ?: return ExecutionResult.failure("Missing required parameter: from")
        val toParam = parameters.node("to").string
            ?: return ExecutionResult.failure("Missing required parameter: to")
        val method = stepParameters.string("method")?.uppercase() ?: "PUT"
        val bearer = stepParameters.string("authorization-bearer").orEmpty()

        val sourcePath = Paths.get(from)
        val target = ConfigurationUtils.translateString(toParam, contextNode)
        // The translated URL may hold a secret, so a message names the parameter as written.
        val targetUrl = target.toHttpUrlOrNull()
            ?: return ExecutionResult.failure("Invalid upload URL: $toParam")

        if (!sourcePath.exists()) {
            return ExecutionResult.failure("File does not exist: $sourcePath")
        }

        if (sourcePath.isDirectory()) {
            return ExecutionResult.failure("Upload source must be a file, not a directory: $sourcePath")
        }

        // Without path and query, which may hold a secret such as a signature or a webhook token.
        logger.info("Uploading file '{}' to '{}'", sourcePath, targetUrl.redact().toString())
        return try {
            upload(sourcePath, targetUrl, method, bearer, context)
        } catch (e: IOException) {
            logger.error("Error during upload", e)
            ExecutionResult.failure("Error during upload: ${e.message}")
        } catch (e: IllegalArgumentException) {
            logger.error("Error during upload", e)
            ExecutionResult.failure("Error during upload: ${e.message}")
        }
    }

    private fun upload(
        sourcePath: Path,
        targetUrl: HttpUrl,
        method: String,
        bearer: String,
        context: WorkflowContext,
    ): ExecutionResult {
        val contentType = Files.probeContentType(sourcePath) ?: "application/octet-stream"
        val requestBody = sourcePath
            .toFile()
            .asRequestBody(contentType.toMediaTypeOrNull())

        val requestBuilder = Request.Builder()
            .url(targetUrl)
            .method(method, requestBody)

        if (bearer.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer $bearer")
        }

        // Uploads of large files may take long; the client's connect, read and write timeouts still apply.
        // Failures name the URL without path and query too.
        val response = httpClient.execute(requestBuilder.build(), Duration.ZERO, targetUrl.redact().toString())
        return response.use { received -> recordResponse(received, context) }
    }

    // Stores the response in the upload variables and returns the step's result.
    private fun recordResponse(response: Response, context: WorkflowContext): ExecutionResult {
        context.setVariable("upload.response.code", response.code.toString())
        context.setVariable("upload.response.body", response.peekBody(MAX_RESPONSE_BODY_BYTES).string())
        return when {
            response.isSuccessful -> {
                logger.info("Upload completed successfully")
                ExecutionResult.success()
            }

            else -> ExecutionResult.failure("Upload failed ${response.code}: ${response.message}")
        }
    }

    companion object {
        // The response body is only kept as a workflow variable, so a short excerpt is enough.
        private const val MAX_RESPONSE_BODY_BYTES = 64L * 1024
    }
}
