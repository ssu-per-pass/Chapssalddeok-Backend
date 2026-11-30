import moe.misakachan.chapssalddeok.domain.interview.InterviewFlow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InterviewFlowTest {
    @Test
    fun `short answers that say they do not know are detected`() {
        listOf("잘 모르겠습니다.", "음... 모르겠어요", "기억이 잘 안 나요", "패스할게요", "그건 잘 몰라요").forEach {
            assertTrue(InterviewFlow.isDontKnow(it), it)
        }
    }

    @Test
    fun `real answers are not treated as not knowing`() {
        assertFalse(InterviewFlow.isDontKnow("캐시 서버를 도입해서 응답 시간을 절반으로 줄였습니다."))
        // 긴 답변 속의 "잘 모르지만"은 모른다는 답이 아니다.
        assertFalse(InterviewFlow.isDontKnow("이 부분은 처음에는 잘 모르겠다고 생각했지만 문서를 읽고 직접 구현해서 팀에 공유했고, 이후 장애 대응에도 그 경험이 큰 도움이 되었습니다."))
    }
}
