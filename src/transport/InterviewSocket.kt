package moe.misakachan.chapssalddeok.transport

import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.ai.Wav
import moe.misakachan.chapssalddeok.domain.interview.InterviewFlow
import moe.misakachan.chapssalddeok.domain.interview.InterviewQuestion
import moe.misakachan.chapssalddeok.domain.interview.InterviewMode
import moe.misakachan.chapssalddeok.domain.interview.InterviewSession
import moe.misakachan.chapssalddeok.domain.interview.InterviewStatus
import java.io.ByteArrayOutputStream

@Serializable
sealed interface ServerEvent {
    @Serializable @SerialName("question")
    /** [lead]는 질문 앞에 면접관이 덧붙이는 짧은 반응(예: 모른다고 답했을 때). 없으면 생략된다. */
    data class Question(val questionId: String, val seq: Int, val depth: Int, val number: Int, val total: Int, val text: String, val lead: String? = null) : ServerEvent

    @Serializable @SerialName("filler")
    data class Filler(val text: String) : ServerEvent

    @Serializable @SerialName("transcript")
    data class Transcript(val questionId: String, val text: String) : ServerEvent

    @Serializable @SerialName("degraded")
    data class Degraded(val reason: String) : ServerEvent

    @Serializable @SerialName("finished")
    data object Finished : ServerEvent

    @Serializable @SerialName("error")
    data class Error(val code: String, val message: String) : ServerEvent
}

@Serializable
sealed interface ClientEvent {
    @Serializable @SerialName("answer.start")
    data class AnswerStart(val questionId: String) : ClientEvent

    @Serializable @SerialName("answer.end")
    data class AnswerEnd(val questionId: String, val durationMs: Int? = null) : ClientEvent

    /** 기기에서 계산한 지표(0.0~1.0 비율). 질문별로 저장되어 리포트에서 평균을 낸다. */
    @Serializable @SerialName("metrics")
    data class Metrics(val questionId: String, val posture: Double? = null, val gazeFrontRatio: Double? = null) : ClientEvent

    @Serializable @SerialName("finish")
    data object Finish : ClientEvent
}

internal val socketJson = Json { classDiscriminator = "type"; ignoreUnknownKeys = true }

private val FILLERS = listOf(
    "네, 알겠습니다. 잠시만 정리해 볼게요.",
    "좋습니다. 한 가지만 더 확인해 보겠습니다.",
    "음, 답변 잘 들었습니다. 잠시만요.",
)

/** 서버 설정. 테스트에서 줄여 쓸 수 있게 분리했다. */
class InterviewSocketConfig(
    val idleTimeoutMs: Long = 5 * 60_000,
    val fillerDelayMs: Long = 1_500,
    val maxAnswerSeconds: Int = 120,
    val minAnswerBytes: Int = Wav.BYTES_PER_SECOND / 3,
)

private suspend fun DefaultWebSocketServerSession.send(event: ServerEvent) {
    outgoing.send(Frame.Text(socketJson.encodeToString(ServerEvent.serializer(), event)))
}

private fun questionEvent(question: InterviewQuestion, all: List<InterviewQuestion>, lead: String? = null) = ServerEvent.Question(
    questionId = question.id,
    seq = question.seq,
    depth = question.depth,
    number = (question.seq - question.depth) / 10,
    total = all.count { it.depth == 0 },
    text = question.text,
    lead = lead,
)

internal fun Route.interviewSocket(services: ApiServices) {
    webSocket("/ws/interviews/{id}") {
        val user = call.currentUser(services.users)
        val session = services.sessions.find(user.id, call.parameters["id"].orEmpty())
        if (session == null) {
            send(ServerEvent.Error("not_found", "Interview session not found"))
            return@webSocket close(CloseReason(CloseReason.Codes.NORMAL, "not_found"))
        }
        val router = services.router
        if (router == null) {
            send(ServerEvent.Error("ai_unconfigured", "AI provider is not configured"))
            return@webSocket close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "ai_unconfigured"))
        }
        if (!services.sessionLimiter.tryAcquire(user.id, session.id)) {
            send(ServerEvent.Error("session_busy", "Too many interviews are running"))
            return@webSocket close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "session_busy"))
        }
        // 같은 면접에 다시 연결하면 이전 연결을 대신한다(끊긴 줄 모르는 연결이 남아 있을 수 있다).
        services.activeSockets.put(session.id, this)?.close(CloseReason(CloseReason.Codes.NORMAL, "replaced"))
        try {
            runInterview(services, session, InterviewFlow(router))
        } finally {
            services.activeSockets.remove(session.id, this)
            services.sessionLimiter.release(user.id, session.id)
        }
    }
}

private suspend fun DefaultWebSocketServerSession.runInterview(services: ApiServices, session: InterviewSession, flow: InterviewFlow) {
    val config = services.socketConfig
    val router = checkNotNull(services.router)

    var all = services.questions.list(session.id)
    if (all.isEmpty()) {
        send(ServerEvent.Error("no_questions", "This interview has no questions"))
        return close(CloseReason(CloseReason.Codes.NORMAL, "no_questions"))
    }
    var current = flow.nextQuestion(all)
    if (current == null) {
        send(ServerEvent.Finished)
        return close(CloseReason(CloseReason.Codes.NORMAL, "finished"))
    }
    if (session.status == InterviewStatus.CREATED) services.sessions.updateStatus(session.id, InterviewStatus.IN_PROGRESS)
    send(questionEvent(current, all))

    var recording: ByteArrayOutputStream? = null
    var overflowed = false
    var degradedSent = false
    val maxBytes = config.maxAnswerSeconds * Wav.BYTES_PER_SECOND

    suspend fun finish() {
        services.sessions.updateStatus(session.id, InterviewStatus.FINISHED)
        send(ServerEvent.Finished)
        close(CloseReason(CloseReason.Codes.NORMAL, "finished"))
    }

    while (true) {
        val frame = try {
            withTimeoutOrNull(config.idleTimeoutMs) { incoming.receive() }
        } catch (e: ClosedReceiveChannelException) {
            return
        } ?: return close(CloseReason(CloseReason.Codes.NORMAL, "idle_timeout"))

        when (frame) {
            is Frame.Binary -> {
                val buffer = recording ?: continue
                val data = frame.data
                if (buffer.size() + data.size > maxBytes) {
                    if (!overflowed) send(ServerEvent.Error("answer_too_long", "Answers are limited to ${config.maxAnswerSeconds} seconds"))
                    overflowed = true
                } else {
                    buffer.write(data)
                }
            }
            is Frame.Text -> {
                val event = try {
                    socketJson.decodeFromString(ClientEvent.serializer(), frame.readText())
                } catch (e: Exception) {
                    send(ServerEvent.Error("bad_event", "Unrecognized message"))
                    continue
                }
                when (event) {
                    is ClientEvent.AnswerStart -> {
                        if (event.questionId != current?.id) {
                            send(ServerEvent.Error("wrong_question", "That is not the current question"))
                        } else {
                            recording = ByteArrayOutputStream()
                            overflowed = false
                        }
                    }
                    is ClientEvent.AnswerEnd -> {
                        val question = current
                        val pcm = recording?.toByteArray()
                        if (question == null || event.questionId != question.id || pcm == null) {
                            send(ServerEvent.Error("wrong_question", "No answer is being recorded for that question"))
                            continue
                        }
                        recording = null
                        if (pcm.size < config.minAnswerBytes) {
                            send(ServerEvent.Error("answer_empty", "The recording was too short"))
                            continue
                        }
                        val seconds = Wav.seconds(pcm.size)
                        val transcript = try {
                            router.transcribe(Wav.wrapPcm16kMono(pcm), seconds, STT_HINT).text
                        } catch (e: AiUnavailableException) {
                            send(ServerEvent.Error("stt_unavailable", "Speech recognition is unavailable. Please answer again."))
                            continue
                        }
                        services.questions.saveAnswer(question.id, transcript, event.durationMs ?: (seconds * 1000).toInt())
                        send(ServerEvent.Transcript(question.id, transcript))
                        all = services.questions.list(session.id)

                        if (!session.followUp) {
                            current = flow.nextQuestion(all)
                            val next = current ?: return finish()
                            send(questionEvent(next, all))
                            continue
                        }
                        val decision = async {
                            try {
                                flow.plan(question, transcript, session.jobRole, all.count { it.depth > 0 }, phone = session.mode == InterviewMode.PHONE)
                            } catch (e: AiUnavailableException) {
                                null
                            }
                        }
                        if (withTimeoutOrNull(config.fillerDelayMs) { decision.await() } == null && !decision.isCompleted) {
                            send(ServerEvent.Filler(FILLERS.random()))
                        }
                        val plan = decision.await()
                        if (plan == null && !degradedSent) {
                            degradedSent = true
                            send(ServerEvent.Degraded("follow_up_unavailable"))
                        }
                        if (plan?.text != null) {
                            current = services.questions.addFollowUp(session.id, question, plan.text)
                            all = services.questions.list(session.id)
                        } else {
                            current = flow.nextQuestion(all)
                        }
                        val next = current
                        if (next == null) return finish()
                        send(questionEvent(next, all, plan?.lead))
                    }
                    is ClientEvent.Metrics -> {
                        // 이 세션의 질문에 대한 값만 저장한다.
                        if (all.any { it.id == event.questionId }) {
                            services.clientMetrics.save(event.questionId, event.posture, event.gazeFrontRatio)
                        }
                    }
                    ClientEvent.Finish -> return finish()
                }
            }
            else -> Unit
        }
    }
}

private const val STT_HINT = "음, 어, 그, 저기, 그러니까 같은 말도 들리는 대로 그대로 적어 주세요. 안녕하세요, 저는 개발자입니다."
