package com.cradleplatform.neptune.manager

import android.util.Log
import com.cradleplatform.neptune.database.daos.FormTemplateV2Dao
import com.cradleplatform.neptune.http_sms_service.http.NetworkResult
import com.cradleplatform.neptune.http_sms_service.http.FormSyncResult
import com.cradleplatform.neptune.http_sms_service.http.RestApi
import com.cradleplatform.neptune.http_sms_service.http.map
import com.cradleplatform.neptune.model.FormTemplateShallowV2
import com.cradleplatform.neptune.model.FormTemplateV2
import com.cradleplatform.neptune.model.FormTemplateV2Entity
import com.cradleplatform.neptune.model.getTranslation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection.HTTP_OK
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FormTemplateV2Manager @Inject constructor(
    private val restApi: RestApi,
    private val formTemplateDao: FormTemplateV2Dao
) {
    suspend fun syncAvailableTemplates(
        reportProgress: suspend (current: Int, total: Int) -> Unit = { _, _ -> }
    ): FormSyncResult = withContext(Dispatchers.IO) {
        try {
            val summaryResult = restApi.getAllClassificationsSummaryV2()
            if (summaryResult !is NetworkResult.Success) {
                return@withContext FormSyncResult(summaryResult.cast(), 0)
            }

            val summaries = summaryResult.value.filter { it.archived != true }.distinctBy { it.id }
            val templates = mutableListOf<FormTemplateV2Entity>()
            var downloadedTemplates = 0
            for (summary in summaries) {
                val cachedTemplate = formTemplateDao.getTemplate(summary.id)?.template
                    ?.takeIf { it.questions != null && it.archived != true }
                val template = if (cachedTemplate != null && cachedTemplate.version == summary.version) {
                    cachedTemplate
                } else {
                    // The summary is shallow; download the full template only when needed.
                    val templateResult = restApi.getFormTemplateV2(summary.id)
                    if (templateResult !is NetworkResult.Success) {
                        return@withContext FormSyncResult(templateResult.cast(), 0)
                    }
                    val downloadedTemplate = templateResult.value
                    require(downloadedTemplate.id == summary.id && downloadedTemplate.questions != null) {
                        "Incomplete form template response for ${summary.id}"
                    }
                    downloadedTemplates++
                    downloadedTemplate
                }
                val completeTemplate = withLanguages(template)
                if (completeTemplate !is NetworkResult.Success) {
                    return@withContext FormSyncResult(completeTemplate.cast(), 0)
                }
                templates.add(FormTemplateV2Entity(template.id, completeTemplate.value, availableForNewForms = true))
                reportProgress(templates.size, summaries.size)
            }

            // Refresh availability only after all required downloads have succeeded.
            formTemplateDao.replaceAvailableTemplates(templates)
            FormSyncResult(NetworkResult.Success(Unit, summaryResult.statusCode), downloadedTemplates)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e(javaClass.simpleName, "V2 form template sync failed", exception)
            FormSyncResult(NetworkResult.NetworkException(exception), 0)
        }
    }

    suspend fun getAvailableTemplates(): NetworkResult<List<FormTemplateShallowV2>> = try {
        val cachedTemplates = formTemplateDao.getAvailableTemplates()
        if (cachedTemplates.isNotEmpty()) {
            NetworkResult.Success(cachedTemplates.map { cached ->
                val template = cached.template
                FormTemplateShallowV2(
                    id = template.id,
                    formClassificationId = template.classification.id.orEmpty(),
                    version = template.version,
                    archived = template.archived == true,
                    name = template.classification.name.getTranslation("English") ?: template.id,
                    dateCreated = template.dateCreated
                )
            }.sortedBy { it.name }, HTTP_OK)
        } else {
            // Before the first sync, keep the existing online selection flow.
            restApi.getAllFormTemplatesV2().map { it.templates }
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        NetworkResult.NetworkException(exception)
    }

    suspend fun getTemplate(id: String): NetworkResult<FormTemplateV2> = try {
        val cachedTemplate = formTemplateDao.getTemplate(id)
        if (cachedTemplate != null) {
            NetworkResult.Success(cachedTemplate.template, HTTP_OK)
        } else {
            val result = restApi.getFormTemplateV2(id)
            if (result is NetworkResult.Success) {
                require(result.value.id == id && result.value.questions != null) {
                    "Incomplete form template response for $id"
                }
                // Only Sync replaces the catalog of templates available for new forms.
                val completeTemplate = withLanguages(result.value)
                val template = (completeTemplate as? NetworkResult.Success)?.value ?: result.value
                formTemplateDao.saveTemplate(FormTemplateV2Entity(id, template))
                NetworkResult.Success(template, result.statusCode)
            } else {
                result
            }
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        NetworkResult.NetworkException(exception)
    }

    suspend fun hasNewerTemplate(template: FormTemplateV2): Boolean {
        val classificationId = template.classification.id ?: return false
        val availableTemplates = try {
            formTemplateDao.getAvailableTemplates()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e(javaClass.simpleName, "Failed to check for a newer V2 template", exception)
            return false
        }

        for (available in availableTemplates) {
            val isSameForm = available.template.classification.id == classificationId
            if (isSameForm && available.template.version > template.version) {
                return true
            }
        }
        return false
    }

    suspend fun cacheTemplate(template: FormTemplateV2) {
        val languages = template.availableLanguages
            ?: formTemplateDao.getTemplate(template.id)?.template?.availableLanguages
        formTemplateDao.saveTemplate(FormTemplateV2Entity(template.id, template.copy(availableLanguages = languages)))
    }

    suspend fun getSubmissionLanguages(template: FormTemplateV2): NetworkResult<List<String>> = try {
        val cached = formTemplateDao.getTemplate(template.id)?.template
        val languages = template.availableLanguages ?: cached?.availableLanguages
        if (languages != null) {
            NetworkResult.Success(languages, HTTP_OK)
        } else {
            // Historical drafts need their own template's languages, not the current catalog.
            withLanguages(template).map { enriched ->
                cacheTemplate((cached ?: template).copy(availableLanguages = enriched.availableLanguages))
                requireNotNull(enriched.availableLanguages)
            }
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        NetworkResult.NetworkException(exception)
    }

    private suspend fun withLanguages(template: FormTemplateV2): NetworkResult<FormTemplateV2> =
        if (template.availableLanguages != null) {
            NetworkResult.Success(template, HTTP_OK)
        } else {
            restApi.getFormTemplateLanguagesV2(template.id).map { response ->
                template.copy(availableLanguages = response.languages.filter { it.isNotBlank() }.distinct())
            }
        }
}
