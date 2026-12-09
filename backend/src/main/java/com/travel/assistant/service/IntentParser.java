package com.travel.assistant.service;

import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;

public interface IntentParser {

    IntentResult parse(IntentParseRequest request);
}
