/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.rocketmq.studio.instance.topic;

import org.apache.rocketmq.studio.WebMvcAuthTestSupport;

import org.apache.rocketmq.studio.common.config.LegacyJackson2Config;
import org.springframework.context.annotation.Import;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.studio.common.domain.enums.TopicPerm;
import org.apache.rocketmq.studio.common.domain.enums.TopicType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TopicController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(LegacyJackson2Config.class)
class TopicControllerTest extends WebMvcAuthTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MetadataService metadataService;

    @MockitoBean
    private org.apache.rocketmq.studio.instance.InstanceService instanceService;

    @MockitoBean
    private TopicProperties topicProperties;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void topicFeaturesShouldExposeTheMixedTypeSwitch() throws Exception {
        when(topicProperties.isMixedTypeEnabled()).thenReturn(true);

        mockMvc.perform(get("/api/topics/features"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.mixedTypeEnabled").value(true));
    }

    @Test
    void listTopicsShouldReturnTopics() throws Exception {
        TopicVO topic = new TopicVO();
        topic.setName("test-topic");
        topic.setWriteQueues(8);
        topic.setReadQueues(8);

        when(metadataService.listTopics(isNull(), isNull(), isNull(), isNull())).thenReturn(List.of(topic));

        mockMvc.perform(get("/api/topics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].name").value("test-topic"))
                .andExpect(jsonPath("$.data[0].writeQueues").value(8));
    }

    @Test
    void listTopicsShouldPassQueryParams() throws Exception {
        when(metadataService.listTopics(isNull(), eq("cluster-1"), eq("NORMAL"), eq("test")))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/topics")
                        .param("clusterId", "cluster-1")
                        .param("type", "NORMAL")
                        .param("search", "test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        verify(metadataService).listTopics(isNull(), eq("cluster-1"), eq("NORMAL"), eq("test"));
    }

    @Test
    void topicRuntimeDiagnosticsShouldPassSelectedInstance() throws Exception {
        BrokerRouteVO route = BrokerRouteVO.builder()
                .brokerName("broker-a")
                .brokerAddr("10.0.0.1:10911")
                .masterAddr("10.0.0.1:10911")
                .brokerAddrs(Map.of(0L, "10.0.0.1:10911", 1L, "10.0.0.2:10911"))
                .brokerIds(List.of(0L, 1L))
                .replicaCount(1)
                .writeQueues(8)
                .readQueues(8)
                .perm(TopicPerm.RW)
                .permCode(6)
                .readable(true)
                .writable(true)
                .topicSysFlag(0)
                .build();
        when(metadataService.getTopicRoutes("instance-a", "orders")).thenReturn(List.of(route));
        when(metadataService.getTopicConsumers("instance-a", "orders")).thenReturn(List.of());

        mockMvc.perform(get("/api/topics/orders/routes").param("instanceId", "instance-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].brokerName").value("broker-a"))
                .andExpect(jsonPath("$.data[0].masterAddr").value("10.0.0.1:10911"))
                .andExpect(jsonPath("$.data[0].brokerIds[1]").value(1))
                .andExpect(jsonPath("$.data[0].replicaCount").value(1))
                .andExpect(jsonPath("$.data[0].readable").value(true))
                .andExpect(jsonPath("$.data[0].writable").value(true));
        mockMvc.perform(get("/api/topics/orders/consumers").param("instanceId", "instance-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(metadataService).getTopicRoutes("instance-a", "orders");
        verify(metadataService).getTopicConsumers("instance-a", "orders");
    }

    @Test
    void topicConsumerPageShouldPassSelectedInstanceAndPaging() throws Exception {
        TopicConsumerPageVO page = TopicConsumerPageVO.builder()
                .items(List.of()).total(3).page(2).pageSize(20).build();
        when(metadataService.getTopicConsumersPage("instance-a", "orders", 2, 20)).thenReturn(page);

        mockMvc.perform(get("/api/topics/orders/consumers/page")
                        .param("instanceId", "instance-a")
                        .param("page", "2")
                        .param("pageSize", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));

        verify(metadataService).getTopicConsumersPage("instance-a", "orders", 2, 20);
    }

    @Test
    void exportTopicsShouldPassFiltersAndSelectedNames() throws Exception {
        when(metadataService.exportTopics("instance-a", null, "FIFO", "orders", List.of("topic-a", "topic-b")))
                .thenReturn("\"Name\"\n\"topic-a\"");

        mockMvc.perform(get("/api/topics/export")
                        .param("instanceId", "instance-a")
                        .param("type", "FIFO")
                        .param("search", "orders")
                        .param("names", "topic-a, topic-b,topic-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("\"Name\"\n\"topic-a\""));

        verify(metadataService).exportTopics("instance-a", null, "FIFO", "orders", List.of("topic-a", "topic-b"));
    }

    @Test
    void topicExportShouldHonorClusterFilter() throws Exception {
        when(metadataService.exportTopics("instance-a", "cluster-a", "FIFO", "orders",
                List.of("topic-a", "topic-b")))
                .thenReturn("\"Name\"\n\"topic-a\"");

        mockMvc.perform(get("/api/topics/export")
                        .param("instanceId", "instance-a")
                        .param("clusterId", "cluster-a")
                        .param("type", "FIFO")
                        .param("search", "orders")
                        .param("names", "topic-a,topic-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("\"Name\"\n\"topic-a\""));

        verify(metadataService).exportTopics("instance-a", "cluster-a", "FIFO", "orders",
                List.of("topic-a", "topic-b"));
    }

    @Test
    void createTopicShouldReturnCreatedTopic() throws Exception {
        TopicVO input = new TopicVO();
        input.setName("new-topic");
        input.setInstanceId("1");
        input.setWriteQueues(16);
        input.setReadQueues(16);

        TopicVO created = new TopicVO();
        created.setName("new-topic");
        created.setWriteQueues(16);
        created.setReadQueues(16);

        when(metadataService.createTopic(any(TopicVO.class))).thenReturn(created);
        when(instanceService.normalizeIdentifier("1")).thenReturn("open-source-local");

        mockMvc.perform(post("/api/topics/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(input)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.name").value("new-topic"))
                .andExpect(jsonPath("$.data.writeQueues").value(16));

        ArgumentCaptor<TopicVO> captor = ArgumentCaptor.forClass(TopicVO.class);
        verify(metadataService).createTopic(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("new-topic");
        assertThat(captor.getValue().getInstanceId()).isEqualTo("open-source-local");
        assertThat(captor.getValue().getWriteQueues()).isEqualTo(16);
        assertThat(captor.getValue().getReadQueues()).isEqualTo(16);
    }

    @Test
    void importTopicsShouldNormalizeInstanceAndDelegateBatch() throws Exception {
        Map<String, Object> body = Map.of(
                "instanceId", "1",
                "topics", List.of(Map.of(
                        "name", "imported-topic",
                        "type", "NORMAL",
                        "writeQueues", 8,
                        "readQueues", 8,
                        "perm", "RW"
                ))
        );
        TopicVO imported = new TopicVO();
        imported.setName("imported-topic");
        when(instanceService.normalizeIdentifier("1")).thenReturn("open-source-local");
        when(metadataService.importTopics(eq("open-source-local"), any()))
                .thenReturn(ImportTopicsResultVO.builder()
                        .imported(1)
                        .failed(0)
                        .topics(List.of(imported))
                        .failures(List.of())
                        .build());

        mockMvc.perform(post("/api/topics/import")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imported").value(1))
                .andExpect(jsonPath("$.data.topics[0].name").value("imported-topic"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CreateTopicDTO>> captor = ArgumentCaptor.forClass(List.class);
        verify(metadataService).importTopics(eq("open-source-local"), captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).getName()).isEqualTo("imported-topic");
        assertThat(captor.getValue().get(0).getWriteQueues()).isEqualTo(8);
    }

    @Test
    void createTopicShouldRejectMissingName() throws Exception {
        mockMvc.perform(post("/api/topics/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "writeQueues": 8,
                                  "readQueues": 8
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("name is required"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void createTopicShouldRejectNegativeQueueCount() throws Exception {
        mockMvc.perform(post("/api/topics/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "new-topic",
                                  "writeQueues": -1,
                                  "readQueues": 8
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("writeQueues must be zero or positive"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void createTopicShouldPassLiteTtlMinutesTest() throws Exception {
        TopicVO created = new TopicVO();
        created.setName("chat");
        created.setLiteTtlMinutes(1440);
        when(metadataService.createTopic(any(TopicVO.class))).thenReturn(created);
        when(instanceService.normalizeIdentifier("1")).thenReturn("open-source-local");

        mockMvc.perform(post("/api/topics/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "instanceId": "1",
                                  "name": "chat",
                                  "type": "LITE",
                                  "writeQueues": 8,
                                  "readQueues": 8,
                                  "liteTtlMinutes": 1440
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liteTtlMinutes").value(1440));

        ArgumentCaptor<TopicVO> captor = ArgumentCaptor.forClass(TopicVO.class);
        verify(metadataService).createTopic(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("chat");
        assertThat(captor.getValue().getLiteTtlMinutes()).isEqualTo(1440);
    }

    @Test
    void createTopicShouldRejectLiteTtlMinutesOutsideBoundsTest() throws Exception {
        mockMvc.perform(post("/api/topics/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "chat",
                                  "type": "LITE",
                                  "writeQueues": 8,
                                  "readQueues": 8,
                                  "liteTtlMinutes": 43201
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("liteTtlMinutes must be between 1 and 43200"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void topicListResponseOmitsTheCreateOnlyLiteTtlTest() throws Exception {
        TopicVO topic = new TopicVO();
        topic.setName("orders");
        topic.setType(TopicType.LITE);
        topic.setWriteQueues(8);
        topic.setReadQueues(8);
        when(metadataService.listTopics(isNull(), isNull(), isNull(), isNull())).thenReturn(List.of(topic));

        // A read path never computes the Lite TTL, so the key must not be advertised at all. The
        // assertion is on the raw body because jsonPath(...).doesNotExist() also passes for an
        // explicit JSON null, which is exactly the shape this guards against.
        String body = mockMvc.perform(get("/api/topics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("orders"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("liteTtlMinutes");
    }

    @Test
    void topicWriteEndpointsShouldRejectNullRequestBody() throws Exception {
        mockMvc.perform(post("/api/topics/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Topic request is required"));

        mockMvc.perform(post("/api/topics/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Topic request is required"));

        mockMvc.perform(post("/api/topics/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Topic delete request is required"));

        mockMvc.perform(post("/api/topics/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Topic send message request is required"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void updateTopicShouldRejectBlankName() throws Exception {

        mockMvc.perform(post("/api/topics/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("name is required"));

        mockMvc.perform(post("/api/topics/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"orders\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("writeQueues is required"));

        verifyNoInteractions(metadataService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"instanceId\":\"instance-a\",\"topic\":\"orders\"}",
        "{\"instanceId\":\"instance-a\",\"topic\":\"orders\",\"body\":null}",
        "{\"instanceId\":\"instance-a\",\"topic\":\"orders\",\"body\":\"\"}"
    })
    void sendRejectsMissingOrEmptyBodyBeforeCallingMetadataTest(String json) throws Exception {
        mockMvc.perform(post("/api/topics/send").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("body must not be empty"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void sendPreservesWhitespaceOnlyBodyTest() throws Exception {
        String body = " \t\n";
        SendMessageDTO request = SendMessageDTO.builder().instanceId("instance-a").topic("orders")
                .body(body).build();

        mockMvc.perform(post("/api/topics/send").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        ArgumentCaptor<SendMessageDTO> captor = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(metadataService).sendMessage(captor.capture());
        assertThat(captor.getValue().getBody()).isEqualTo(body);
    }

    @Test
    void updateTopicBindsLiteTtlMinutesSoTheServiceCanRejectItTest() throws Exception {
        TopicVO updated = new TopicVO();
        updated.setName("chat");
        when(metadataService.updateTopic(any(TopicVO.class))).thenReturn(updated);

        mockMvc.perform(post("/api/topics/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "instanceId": "1",
                                  "name": "chat",
                                  "type": "LITE",
                                  "liteTtlMinutes": 60
                                }
                                """))
                .andExpect(status().isOk());

        // UpdateTopicDTO binds the create-only field on purpose: MetadataService turns it into an
        // explicit 400 instead of the request being accepted with the TTL silently dropped.
        ArgumentCaptor<TopicVO> captor = ArgumentCaptor.forClass(TopicVO.class);
        verify(metadataService).updateTopic(captor.capture());
        assertThat(captor.getValue().getLiteTtlMinutes()).isEqualTo(60);
    }

    @Test
    void sendMessageShouldReturnResult() throws Exception {
        SendMessageDTO request = SendMessageDTO.builder()
                .topic("test-topic")
                .tag("TagA")
                .body("hello world")
                .build();

        SendMessageVO result = SendMessageVO.builder()
                .msgId("msg-001")
                .sendTime(1720000000000L)
                .offsetMsgId("offset-001")
                .build();

        when(metadataService.sendMessage(any(SendMessageDTO.class))).thenReturn(result);

        mockMvc.perform(post("/api/topics/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.msgId").value("msg-001"))
                .andExpect(jsonPath("$.data.offsetMsgId").value("offset-001"));
    }

    @Test
    void deleteTopicShouldReturnSuccess() throws Exception {
        mockMvc.perform(post("/api/topics/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("instanceId", "instance-a", "name", "test-topic"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"));

        verify(metadataService).deleteTopic(eq("instance-a"), eq("test-topic"));
    }

    @Test
    void deleteTopicRequiresInstanceTest() throws Exception {
        mockMvc.perform(post("/api/topics/delete").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"orders\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(metadataService);
    }

    @Test
    void deleteTopicReportsOwnershipConflictTest() throws Exception {
        org.mockito.Mockito.doThrow(new org.apache.rocketmq.studio.common.exception.BusinessException(409, "Ownership conflict"))
                .when(metadataService).deleteTopic("instance-a", "orders");
        mockMvc.perform(post("/api/topics/delete").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"instance-a\",\"name\":\"orders\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409));
    }

    @Test
    void deleteTopicShouldRejectMissingName() throws Exception {
        mockMvc.perform(post("/api/topics/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"instance-a\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("name is required"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void deleteTopicShouldRejectBlankName() throws Exception {
        mockMvc.perform(post("/api/topics/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("instanceId", "instance-a", "name", " "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("name is required"));

        verifyNoInteractions(metadataService);
    }

    @Test
    void sendMessageShouldRejectMissingTopic() throws Exception {
        mockMvc.perform(post("/api/topics/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"hello\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("topic is required"));

        verifyNoInteractions(metadataService);
    }
}
