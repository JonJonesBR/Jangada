package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeTaskListTest {
    private val list = ClaudeTaskList()
    private var calls = 0

    private fun create(subject: String, id: String): Boolean {
        val call = "c${++calls}"
        assertFalse("sem o número, a tarefa ainda não pode ser mudada", list.onCall(call, "TaskCreate", JSONObject().put("subject", subject)))
        return list.onResult(call, false, JSONObject().put("task", JSONObject().put("id", id)), "ok")
    }

    private fun update(vararg fields: Pair<String, String>) =
        list.onCall("u", "TaskUpdate", JSONObject().apply { fields.forEach { (key, value) -> put(key, value) } })

    private fun shown() = list.entries.map { "${it.text}:${it.status}" }

    @Test
    fun tarefasUmaDeCadaVez() {
        assertTrue(create("Ler", "1"))
        assertTrue(create("Escrever", "2"))
        assertTrue(create("Extra", "3"))
        assertTrue(update("taskId" to "1", "status" to "completed"))
        // Nome de campo que o Claude às vezes erra.
        assertTrue(update("task_id" to "2", "status" to "in_progress", "subject" to "Escrever os testes"))
        assertTrue(update("id" to "3", "status" to "deleted"))
        assertEquals(listOf("Ler:completed", "Escrever os testes:in_progress"), shown())
        assertFalse("tarefa que não existe", update("taskId" to "9", "status" to "completed"))
        assertFalse("sem número", update("status" to "completed"))
    }

    @Test
    fun semOObjetoONumeroVemDoTexto() {
        list.onCall("a", "TaskCreate", JSONObject().put("subject", "Ler"))
        assertTrue(list.onResult("a", false, null, "Task #7 created successfully: Ler"))
        list.onCall("b", "TaskCreate", JSONObject().put("subject", "Escrever"))
        val blocks = JSONArray().put(JSONObject().put("type", "text").put("text", "Task #8 created successfully: Escrever"))
        assertTrue(list.onResult("b", false, null, blocks))
        assertEquals(listOf("7", "8"), list.entries.map { it.id })
    }

    @Test
    fun resultadoComErroOuDeOutraAcaoNaoMudaNada() {
        list.onCall("a", "TaskCreate", JSONObject().put("subject", "Ler"))
        assertFalse(list.onResult("a", true, null, "Task #1"))
        assertFalse(list.onResult("outra", false, null, "Task #2"))
        assertFalse(list.onCall("l", "TaskList", null))
        assertEquals(emptyList<String>(), shown())
    }

    @Test
    fun listaProntaDaLugarAOutra() {
        create("Antiga", "1")
        update("taskId" to "1", "status" to "completed")
        assertFalse(list.restarted)
        create("Nova", "2")
        assertTrue(list.restarted)
        create("Nova 2", "3")
        assertFalse(list.restarted)
        assertEquals(listOf("Nova:pending", "Nova 2:pending"), shown())
    }

    @Test
    fun retomarContinuaAMesmaLista() {
        list.resume(ChatItem.Plan(listOf(PlanEntry("Ler", "in_progress", "1"))))
        assertTrue(update("taskId" to "1", "status" to "completed"))
        assertEquals(listOf("Ler:completed"), shown())
    }

    @Test
    fun formatoAntigoTrocaAListaInteira() {
        val todos = JSONArray().put(JSONObject().put("content", "Ler").put("status", "completed"))
        assertTrue(list.onCall("w", "TodoWrite", JSONObject().put("todos", todos)))
        assertEquals(listOf("Ler:completed"), shown())
        assertTrue(ClaudeTaskList.handles("TodoWrite"))
        assertFalse(ClaudeTaskList.handles("Task"))
    }

    @Test
    fun aEconomiaNaoPedeALista() {
        assertEquals("export CLAUDE_CODE_ENABLE_TODO_TOOLS=1; ", ClaudeTaskList.envPrefix(economy = false))
        assertEquals("", ClaudeTaskList.envPrefix(economy = true))
    }
}
