#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Vyme Agent balance query sample script (demo_balance.py) - usage-based Adaptive Card template

This script shows how to return Adaptive Card data with balance, usage stats and quick console actions for a Vyme Agent provider.
"""

import json
import os
import sys

def main():
    # Simulate the balance and consumption details returned from the interface
    data = {
        "type": "AdaptiveCard",
        "version": "1.5",
        "compact": {
            "type": "Row",
            "spacing": "Medium",
            "items": [
                { "type": "StatusDot", "color": "Good" },
                { "type": "TextBlock", "text": "Available balance $18.42", "weight": "Bolder" },
                { "type": "TextBlock", "text": "(Today $0.45)", "size": "Small", "isSubtle": True }
            ]
        },
        "body": [
            {
                "type": "ColumnSet",
                "columns": [
                    {
                        "type": "Column",
                        "width": "stretch",
                        "items": [
                            { "type": "TextBlock", "text": "Current available balance", "size": "Small", "isSubtle": True },
                            { "type": "TextBlock", "text": "$18.42", "size": "ExtraLarge", "weight": "Bolder", "color": "Good" },
                            { "type": "TextBlock", "text": "≈ ¥132.60 CNY", "size": "Small", "isSubtle": True }
                        ]
                    },
                    {
                        "type": "Column",
                        "width": "stretch",
                        "separator": True,
                        "items": [
                            { "type": "TextBlock", "text": "Cumulative consumption this month", "size": "Small", "isSubtle": True },
                            { "type": "TextBlock", "text": "$6.58", "size": "ExtraLarge", "weight": "Bolder", "color": "Accent" },
                            { "type": "TextBlock", "text": "Spend $0.45 today", "size": "Small", "isSubtle": True }
                        ]
                    }
                ]
            },
            { "type": "Divider" },
            {
                "type": "FactSet",
                "facts": [
                    { "title": "Current billing mode", "value": "Official original price (no magnification)" },
                    { "title": "Token remaining", "value": "12,450,000" },
                    { "title": "Rate Limiting", "value": "500 RPM" }
                ]
            }
        ],
        "actions": [
            {
                "type": "Action.OpenUrl",
                "title": "Management Console",
                "url": "https://api.openai.com",
                "icon": "external-link"
            }
        ]
    }

    print(json.dumps(data, ensure_ascii=False))

if __name__ == "__main__":
    main()
