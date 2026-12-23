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
package cmd

import (
	"encoding/json"
	"fmt"
	"io"
	"maps"
	"slices"
	"strings"

	toolcatalog "github.com/apache/rocketmq-dashboard/rmqctl/internal/catalog"
	"github.com/apache/rocketmq-dashboard/rmqctl/internal/output"
)

func renderTable(w, errOut io.Writer, tool toolcatalog.Tool, result any) error {
	if tool.ViewHint != "table" {
		return output.JSON(w, result)
	}
	rows, err := tableRows(result, tool.TableDataKey)
	if err != nil {
		return fmt.Errorf("tool %s returned invalid table output: %w", tool.Name, err)
	}
	if len(rows) == 0 {
		return output.JSON(w, result)
	}
	if err := output.Rows(w, rows, tableColumns(rows)); err != nil {
		return err
	}
	if tool.Name == "rmq.message.query" || tool.Name == "rmq.message.query_by_topic" {
		payload, _ := result.(map[string]any)
		if payload["resultMayBeTruncated"] == true {
			_, err := fmt.Fprintf(errOut, "WARNING: Results may be incomplete (resultMayBeTruncated=true) due to provider budgets, an unfinished scan, or the output limit; skippedCount=%v counts only rows omitted by the output limit. More messages may exist.\n", payload["skippedCount"])
			return err
		}
	}
	if notice := pagedTableNotice(result, len(rows)); notice != "" {
		_, err := fmt.Fprint(errOut, notice)
		return err
	}
	return nil
}

// pagedTableNotice reports the page a table view is showing. Every paged listing carries page,
// pageSize and total, and the default page size is the server's 20, so a table that prints one page
// must not read as the whole list. The note goes to stderr and leaves stdout to the rows, the way
// the message tools' truncation warning does.
func pagedTableNotice(result any, shown int) string {
	payload, ok := result.(map[string]any)
	if !ok {
		return ""
	}
	page := payloadNumber(payload["page"])
	pageSize := payloadNumber(payload["pageSize"])
	total := payloadNumber(payload["total"])
	if page < 1 || pageSize < 1 || total <= int64(shown) {
		return ""
	}
	pages := (total + pageSize - 1) / pageSize
	return fmt.Sprintf(
		"WARNING: the table shows page %d of %d (%d of %d rows); pass --page/--page-size to see the rest, or --output json for the full payload.\n",
		page, pages, shown, total)
}

// payloadNumber accepts the json.Number values the client decodes with UseNumber plus the plain
// integers a future or stubbed payload may carry; anything else means the field is absent.
func payloadNumber(value any) int64 {
	switch typed := value.(type) {
	case json.Number:
		number, err := typed.Int64()
		if err != nil {
			return 0
		}
		return number
	case float64:
		return int64(typed)
	case int64:
		return typed
	case int:
		return int64(typed)
	default:
		return 0
	}
}

func tableRows(result any, dataKey string) ([]map[string]any, error) {
	if dataKey == "" {
		return output.MapsFromAny(result)
	}
	payload, ok := result.(map[string]any)
	if !ok {
		return nil, fmt.Errorf("expected an object containing %q, got %T", dataKey, result)
	}
	value, exists := payload[dataKey]
	if !exists {
		return nil, fmt.Errorf("missing table data field %q", dataKey)
	}
	return output.MapsFromAny(value)
}

func tableColumns(rows []map[string]any) []output.Column {
	keys := make(map[string]struct{})
	for _, row := range rows {
		for key := range row {
			keys[key] = struct{}{}
		}
	}
	names := slices.Sorted(maps.Keys(keys))
	columns := make([]output.Column, 0, len(names))
	for _, name := range names {
		columns = append(columns, output.Column{Header: strings.ToUpper(name), Key: name})
	}
	return columns
}
